package lab.doppio.bloom.app.outreach

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.app.TestPorts
import lab.doppio.bloom.app.di.configModule
import lab.doppio.bloom.app.di.useCasesModule
import lab.doppio.bloom.app.testConfig
import lab.doppio.bloom.core.usecase.FakeInstanceLock
import lab.doppio.bloom.core.usecase.WEDNESDAY_MORNING
import lab.doppio.bloom.core.usecase.clockAt
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class SchedulerTest {
    private val time = TestTimeSource()

    /** Starts the real loops on fakes, runs their first pass, then hands the scheduler to [check]. */
    private fun afterFirstPass(leader: Boolean, check: (Scheduler) -> Unit) = runTest {
        val app = koinApplication { modules(configModule(testConfig(), clockAt(WEDNESDAY_MORNING)), TestPorts().module(), useCasesModule) }
        val loops = Job()
        try {
            val koin = app.koin
            val scheduler = Scheduler(LeaderGate(FakeInstanceLock(held = leader, free = leader)), koin.get(), koin.get(), koin.get(), koin.get(), koin.get(), time = time)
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
}
