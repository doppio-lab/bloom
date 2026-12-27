package lab.doppio.bloom.agents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.AgentRunRepository
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The daily budget between two runs of one research, and what a cancelled run leaves. Frozen before the LLM library changes. */
class BudgetAndCancellationFreezeTest {
    /** Counts what the runs logged so far used, as the real table does. */
    private class CountingRuns(val log: FakeAgentRunRepository = FakeAgentRunRepository()) : AgentRunRepository by log {
        override suspend fun tokensSince(since: Instant): Long = log.runs.sumOf { (it.inTok + it.outTok).toLong() }
    }

    @Test
    fun `le budget atteint pendant l'exploration arrête la recherche avant la synthèse, citations gardées`() = runTest {
        val script = ScriptedModel(
            Reply(tools = listOf(readPage(HOME), recordQuote(HOME, "Notre équipe mobile recrute")), inputTokens = 900, outputTokens = 50),
            Reply("Fini.", inputTokens = 900, outputTokens = 50),
        )
        val runs = CountingRuns()
        val run = ResearchRun(script, runs = runs, dailyTokenBudget = 1_000)

        assertFailsWith<TokenBudgetExceeded> { run.start() }

        assertEquals(2, script.calls.size, "a run in progress is never cut, even over the budget")
        assertEquals(listOf("research-explore" to true), runs.log.runs.map { it.agent to it.success }, "a refused run writes no row")
        assertEquals(listOf("Notre équipe mobile recrute"), run.facts.map { it.statement })
        assertTrue(run.dossiers.isEmpty() && run.scores.isEmpty())
    }

    /** Part of DEFECT 3, may CHANGE ON PURPOSE in its commit: the refusal is swallowed with every other error of the exploration. */
    @Test
    fun `budget déjà épuisé et aucun fait connu, la recherche se termine comme une réussite`() = runTest {
        val script = ScriptedModel(Reply("jamais demandé"))
        val run = ResearchRun(script, runs = FakeAgentRunRepository(tokensToday = 1_000), dailyTokenBudget = 1_000)

        run.start()

        assertTrue(script.calls.isEmpty())
        assertEquals(1, run.scores.size)
    }

    /** Suspends before it writes, as the PostgreSQL repository does: a cancelled coroutine never gets to the insert. */
    private class SuspendingRuns(val log: FakeAgentRunRepository = FakeAgentRunRepository()) : AgentRunRepository by log {
        override suspend fun logAgentRun(agent: String, accountId: AccountId?, model: String, inTok: Int, outTok: Int, durationMs: Long, success: Boolean, error: String?) =
            withContext(Dispatchers.IO) { log.logAgentRun(agent, accountId, model, inTok, outTok, durationMs, success, error) }
    }

    /** DEFECT 3, CHANGES ON PURPOSE in its own commit: the tokens already paid should be logged. */
    @Test
    fun `une exécution annulée n'écrit aucune ligne, ses tokens échappent au budget`() = runBlocking {
        suspend fun cancelled(run: suspend (RunTracker, CompletableDeferred<Unit>) -> Unit): List<FakeAgentRunRepository.Run> {
            val runs = SuspendingRuns()
            val waiting = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.Default) { run(RunTracker(runs, clock = fixedClock), waiting) }
            waiting.await()
            job.cancelAndJoin()
            return runs.log.runs
        }

        assertEquals(emptyList(), cancelled { tracker, waiting ->
            tracker.track<Unit>("writer", 1, testModel) { TokenCounter.current()?.add(80, 40); waiting.complete(Unit); awaitCancellation() }
        })
        assertEquals(emptyList(), cancelled { tracker, waiting ->
            val counter = TokenCounter()
            tracker.trackAgent("weekly-coach", null, testModel, counter) { counter.add(80, 40); waiting.complete(Unit); awaitCancellation() }
        })
    }
}
