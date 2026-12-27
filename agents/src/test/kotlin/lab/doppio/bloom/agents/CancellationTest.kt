package lab.doppio.bloom.agents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.AgentRunRepository
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a stop of the server leaves behind a research or a run in progress. */
class CancellationTest {
    /** Starts [block], cancels it once [started] and returns what it threw. */
    private fun cancelled(started: CompletableDeferred<Unit>, block: suspend () -> Unit): Throwable? = runBlocking {
        withTimeout(20_000) {
            var thrown: Throwable? = null
            val job = launch(Dispatchers.Default) { runCatching { block() }.onFailure { thrown = it } }
            started.await()
            job.cancelAndJoin()
            thrown
        }
    }

    /** What the repository does with a row. */
    private class Runs(val log: FakeAgentRunRepository = FakeAgentRunRepository(), private val write: suspend (insert: () -> Unit) -> Unit) : AgentRunRepository by log {
        override suspend fun logAgentRun(agent: String, accountId: AccountId?, model: String, inTok: Int, outTok: Int, durationMs: Long, success: Boolean, error: String?) =
            write { log.runs += FakeAgentRunRepository.Run(agent, accountId, model, inTok, outTok, success, error) }
    }

    private fun databaseRuns() = Runs { insert -> withContext(Dispatchers.IO) { insert() } }

    // --- A research ---------------------------------------------------------------------------------------

    @Test
    fun `annuler une recherche pendant une source l'arrête là`() {
        val sources = listOf("App Store", "Google Play", "Annuaire", "France Travail")
        for ((index, slow) in sources.withIndex()) {
            val started = CompletableDeferred<Unit>()
            val asked = mutableListOf<String>()
            val script = ScriptedModel(Reply("jamais demandé"))
            val run = ResearchRun(script, source = { name -> asked += name; if (name == slow) { started.complete(Unit); awaitCancellation() } })

            LoggedLines().use { log ->
                assertIs<CancellationException>(cancelled(started) { run.start() }, slow)
                assertFalse("indisponible" in log.text, "a stop is not a source out of order: ${log.text}")
            }
            assertEquals(sources.take(index + 1), asked)
            assertTrue(script.calls.isEmpty() && run.scores.isEmpty(), slow)
        }
    }

    @Test
    fun `annuler une recherche pendant l'exploration ne lance pas la synthèse et garde le compte des tokens`() {
        val started = CompletableDeferred<Unit>()
        val script = ScriptedModel { _, number -> if (number == 1) Reply(tools = listOf(readPage(HOME))) else { started.complete(Unit); awaitCancellation() } }
        val runs = databaseRuns()
        val run = ResearchRun(script, known = listOf(knownFact), runs = runs)

        LoggedLines().use { log ->
            assertIs<CancellationException>(cancelled(started) { run.start() })
            assertFalse("Exploration du site échouée" in log.text, log.text)
        }

        assertEquals(2, script.calls.size, "the synthesis is not asked for")
        assertTrue(run.dossiers.isEmpty() && run.scores.isEmpty(), "the account is still to be researched")
        val row = runs.log.runs.single()
        assertEquals(listOf("research-explore", false, "Exécution annulée", 10, 5), listOf(row.agent, row.success, row.error, row.inTok, row.outTok))
    }

    @Test
    fun `une source dont le délai propre expire n'arrête pas la recherche`() = runTest {
        val script = ScriptedModel(Reply("Rien à citer."))
        val run = ResearchRun(script, source = { withTimeout(1) { awaitCancellation() } })

        run.start()

        assertEquals(1, script.calls.size)
        assertEquals(1, run.scores.size)
    }

    // --- The row of a run ---------------------------------------------------------------------------------

    @Test
    fun `une base déjà fermée ne cache pas l'annulation`() {
        val started = CompletableDeferred<Unit>()
        val tracker = RunTracker(Runs { error("pool fermé") }, clock = fixedClock)

        LoggedLines().use { log ->
            val thrown = cancelled(started) { tracker.track<Unit>("writer", 1, testModel) { TokenCounter.current()?.add(80, 40); started.complete(Unit); awaitCancellation() } }
            assertIs<CancellationException>(thrown)
            assertContains(log.text, "writer")
            assertContains(log.text, "120 tokens")
        }
    }

    @Test
    fun `annuler pendant l'écriture d'une réussite ne laisse qu'une ligne`() {
        val inserted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val runs = Runs { insert -> withContext(Dispatchers.IO) { insert(); inserted.complete(Unit); release.await() } }
        val tracker = RunTracker(runs, clock = fixedClock)

        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.track("writer", 1, testModel) {} }
            inserted.await()
            job.cancel()
            release.countDown()
            job.join()
        }

        assertEquals(listOf(true), runs.log.runs.map { it.success })
    }

    @Test
    fun `un délai dépassé dans une exécution est un échec, pas une annulation`() = runTest {
        val runs = databaseRuns()
        assertFailsWith<CancellationException> {
            RunTracker(runs, clock = fixedClock).track<Unit>("writer", 1, testModel) { withTimeout(1) { awaitCancellation() } }
        }
        val row = runs.log.runs.single()
        assertFalse(row.success)
        assertFalse("annulée" in row.error.orEmpty(), row.error)
    }
}
