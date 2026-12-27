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
import kotlin.test.assertFalse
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

    /** Before, it ended as a success: the account passed for researched and was not taken again. */
    @Test
    fun `budget déjà épuisé, la recherche échoue et le compte reste à rechercher`() = runTest {
        for (known in listOf(emptyList(), listOf(knownFact))) {
            val script = ScriptedModel(Reply("jamais demandé"))
            val runs = FakeAgentRunRepository(tokensToday = 1_000)
            val run = ResearchRun(script, known = known, runs = runs, dailyTokenBudget = 1_000)

            LoggedLines().use { log ->
                assertFailsWith<TokenBudgetExceeded> { run.start() }
                assertFalse("Exploration du site échouée" in log.text, log.text)
            }

            assertTrue(script.calls.isEmpty())
            assertTrue(run.scores.isEmpty() && run.dossiers.isEmpty() && run.events.events.isEmpty())
            assertTrue(runs.runs.isEmpty(), "a refused run writes no row")
            assertEquals(known, run.facts, "what was known stays")
        }
    }

    @Test
    fun `budget déjà épuisé, la note du coach est refusée sans appel au modèle`() = runTest {
        val script = ScriptedModel(Reply("jamais demandé"))
        val runs = FakeAgentRunRepository(tokensToday = 1_000)

        assertFailsWith<TokenBudgetExceeded> { CoachRun(script, runs, dailyTokenBudget = 1_000).start() }

        assertTrue(script.calls.isEmpty() && runs.runs.isEmpty())
    }

    /** Suspends before it writes, as the PostgreSQL repository does: without protection, a cancelled coroutine never gets to the insert. */
    private class SuspendingRuns(val log: FakeAgentRunRepository = FakeAgentRunRepository()) : AgentRunRepository by log {
        override suspend fun logAgentRun(agent: String, accountId: AccountId?, model: String, inTok: Int, outTok: Int, durationMs: Long, success: Boolean, error: String?) =
            withContext(Dispatchers.IO) { log.logAgentRun(agent, accountId, model, inTok, outTok, durationMs, success, error) }
    }

    /** Before, it wrote no row at all: what it had paid for was missing from the daily budget. */
    @Test
    fun `une exécution annulée écrit sa ligne, avec les tokens déjà payés`() = runBlocking {
        val runs = SuspendingRuns()
        val waiting = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            testTracker(runs).track<Unit>("writer", 1, testModel) { TokenCounter.current()?.add(80, 40); waiting.complete(Unit); awaitCancellation() }
        }
        waiting.await()
        job.cancelAndJoin()

        assertEquals(listOf(FakeAgentRunRepository.Run("writer", 1, testModel.value, 80, 40, success = false, error = "Exécution annulée")), runs.log.runs)
    }
}
