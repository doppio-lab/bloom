package lab.doppio.bloom.app.outreach

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.app.TestPorts
import lab.doppio.bloom.app.config.BloomConfig
import lab.doppio.bloom.app.di.configModule
import lab.doppio.bloom.app.di.useCasesModule
import lab.doppio.bloom.app.testConfig
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.usecase.FakeInstanceLock
import lab.doppio.bloom.core.usecase.WEDNESDAY_MORNING
import lab.doppio.bloom.core.usecase.clockAt
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class SchedulerTest {
    private val time = TestTimeSource()

    /** Starts the real loops on fakes, runs their first pass, then hands the scheduler to [check]. */
    private fun afterFirstPass(leader: Boolean, ports: TestPorts = TestPorts(), config: BloomConfig = testConfig(), check: TestScope.(Scheduler) -> Unit) = runTest {
        val app = koinApplication { modules(configModule(config, clockAt(WEDNESDAY_MORNING)), ports.module(), useCasesModule) }
        val loops = Job()
        try {
            val koin = app.koin
            val scheduler = Scheduler(LeaderGate(FakeInstanceLock(held = leader, free = leader)), koin.get(), koin.get(), koin.get(), koin.get(), koin.get(), koin.get(), time = time)
            scheduler.start(CoroutineScope(loops + StandardTestDispatcher(testScheduler)))
            runCurrent()
            check(scheduler)
        } finally {
            loops.cancel()
            app.close()
            stopKoin()
        }
    }

    @Test
    fun `une boucle qui ne finit plus ses passages est signalée`() = afterFirstPass(leader = true) { scheduler ->
        time += 59.minutes
        assertFalse(scheduler.stalled(), "a long planning pass is not a stall")
        time += 2.minutes
        assertTrue(scheduler.stalled())
    }

    @Test
    fun `une instance en attente n'a pas de boucle en panne`() = afterFirstPass(leader = false) { scheduler ->
        time += 600.minutes
        assertFalse(scheduler.stalled())
    }

    private val mailbox = "MAILBOXES" to "a@doppio.test:pw:A"

    private fun TestPorts.approvedEmail() = drafts.add(sequences.addEnrollment(contacts.add().id).id, DraftStatus.APPROVED)

    @Test
    fun `un email approuvé en mode test ne part pas au premier démarrage en réel`() {
        val ports = TestPorts()
        val draft = ports.approvedEmail()
        val real = testConfig("DRY_RUN" to "false", mailbox, "PUBLIC_BASE_URL" to "https://bloom.doppio.test")
        afterFirstPass(leader = true, ports, real) {
            assertTrue(ports.mailSender.sent.isEmpty())
            assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(draft.id))
            assertEquals(SendingMode.REAL, ports.modes.state.mode)
        }
    }

    @Test
    fun `aucune boucle ne démarre tant que le changement de mode échoue, puis tout reprend`() {
        val ports = TestPorts().apply { modes.failure = IllegalStateException("base injoignable") }
        val draft = ports.approvedEmail()
        afterFirstPass(leader = true, ports, testConfig(mailbox)) { scheduler ->
            assertEquals(DraftStatus.APPROVED, ports.drafts.status(draft.id), "the sending loop is not running")
            assertTrue(scheduler.stalled(), "health must say so")

            ports.modes.failure = null
            advanceTimeBy(31.seconds)
            runCurrent()
            assertEquals(DraftStatus.SIMULATED, ports.drafts.status(draft.id))
            assertFalse(scheduler.stalled())
        }
    }
}
