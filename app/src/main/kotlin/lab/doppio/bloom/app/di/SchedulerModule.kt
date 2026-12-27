package lab.doppio.bloom.app.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import lab.doppio.bloom.app.outreach.LeaderGate
import lab.doppio.bloom.app.outreach.Scheduler
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Scope for work started from the dashboard (discovery, research). */
val BACKGROUND = named("background")

/** Scope of the scheduler loops. */
val LOOPS = named("loops")

/** What a stop waits at most for each scope. Far below the `stop_grace_period` of production, after which the process is killed. */
private val STOP_WAIT: Duration = 2.seconds

/** Cancels the work and lets it end: the database is closed right after, and an agent run still has its row to write. */
private fun CoroutineScope.stop() {
    val work = coroutineContext.job
    work.cancel()
    runBlocking { withTimeoutOrNull(STOP_WAIT) { work.join() } }
}

/** The background loops and the two scopes they and the dashboard run in. Closing Koin stops both. */
val schedulerModule: Module = module {
    single(LOOPS) { CoroutineScope(SupervisorJob() + Dispatchers.Default) } onClose { it?.stop() }
    single(BACKGROUND) { CoroutineScope(SupervisorJob() + Dispatchers.Default) } onClose { it?.stop() }
    singleOf(::LeaderGate)
    single { Scheduler(get(), get(), get(), get(), get(), get(), get(), intervals = get()) }
}
