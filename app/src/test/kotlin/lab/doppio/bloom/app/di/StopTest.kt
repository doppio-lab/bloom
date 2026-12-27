package lab.doppio.bloom.app.di

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.koin.dsl.koinApplication
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** The database is closed right after Koin: what the background work still has to write must be written by then. */
class StopTest {
    @Test
    fun `l'arrêt attend que le travail annulé ait écrit ce qu'il doit`() {
        for (name in listOf(LOOPS, BACKGROUND)) {
            val koin = koinApplication { modules(schedulerModule) }
            val started = CompletableDeferred<Unit>()
            val written = mutableListOf<String>()
            koin.koin.get<CoroutineScope>(name).launch {
                try { started.complete(Unit); awaitCancellation() } finally { withContext(NonCancellable) { delay(200); written += "ligne" } }
            }
            runBlocking { started.await() }

            koin.close()

            assertEquals(listOf("ligne"), written.toList(), "$name")
        }
    }

    @Test
    fun `un travail qui ne s'arrête pas ne bloque pas l'arrêt`() {
        val koin = koinApplication { modules(schedulerModule) }
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        koin.koin.get<CoroutineScope>(BACKGROUND).launch { started.complete(Unit); release.await() }
        runBlocking { started.await() }

        try {
            assertTrue(measureTime { koin.close() } < 5.seconds)
        } finally {
            release.countDown()
        }
    }
}
