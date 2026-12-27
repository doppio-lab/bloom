package lab.doppio.bloom.app.web

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import lab.doppio.bloom.app.TestPorts
import lab.doppio.bloom.app.admin
import lab.doppio.bloom.app.routeTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.usecase.FakeResearcher
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A research runs after its request was answered: the log is all that says how it ended. */
class ResearchLogTest {
    private class Lines : AutoCloseable {
        val events = CopyOnWriteArrayList<ILoggingEvent>()
        private val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        private val appender = object : AppenderBase<ILoggingEvent>() { override fun append(event: ILoggingEvent) { events += event } }

        init { appender.start(); root.addAppender(appender) }

        /** The warnings and errors about a research or a discovery. */
        val problems: List<ILoggingEvent> get() = events.filter { it.level.isGreaterOrEqual(Level.WARN) && ("echerche" in it.formattedMessage || "écouverte" in it.formattedMessage) }

        suspend fun problem(): ILoggingEvent = withContext(Dispatchers.Default) { withTimeout(10_000) { while (problems.isEmpty()) delay(10); problems.single() } }

        override fun close() { root.detachAppender(appender) }
    }

    private fun TestPorts.accounts(vararg ids: Long) {
        accounts.rows = ids.map { AccountRow(Account(it, "Compte $it"), 60, 0, 0, 0, null, emptyList(), null) }
    }

    private val spent = "Budget de 1000 tokens du jour atteint"

    @Test
    fun `le budget atteint reporte la recherche d'un compte, en une ligne`() = Lines().use { log ->
        routeTest { ports ->
            ports.accounts(10)
            ports.research = { throw AgentBudgetExceeded(spent) }
            client.post("/api/accounts/10/research") { admin() }

            val line = log.problem()
            assertEquals("Recherche du compte 10 reportée : $spent", line.formattedMessage)
            assertNull(line.throwableProxy, "expected, so no stack trace")
        }
    }

    @Test
    fun `une recherche en échec garde sa trace`() = Lines().use { log ->
        routeTest { ports ->
            ports.accounts(10)
            ports.research = { error("base coupée") }
            client.post("/api/accounts/10/research") { admin() }

            val line = log.problem()
            assertEquals("Recherche échouée pour le compte 10", line.formattedMessage)
            assertNotNull(line.throwableProxy)
        }
    }

    @Test
    fun `le lot lancé depuis la page dit en une ligne combien de comptes attendent`() = Lines().use { log ->
        routeTest { ports ->
            ports.accounts(1, 2, 3)
            ports.research = { id -> if (id == 1L) FakeResearcher().research(id) else throw AgentBudgetExceeded(spent) }
            client.post("/api/discovery/run") { admin() }

            val line = log.problem()
            assertEquals("Recherche arrêtée, 2 compte(s) en attente : $spent", line.formattedMessage)
            assertNull(line.throwableProxy)
        }
    }

    @Test
    fun `un arrêt du serveur n'est pas une recherche en échec`() {
        for (path in listOf("/api/accounts/10/research", "/api/discovery/run")) Lines().use { log ->
            var cancelled = false
            routeTest { ports ->
                ports.accounts(10)
                val started = CompletableDeferred<Unit>()
                ports.research = { try { started.complete(Unit); awaitCancellation() } finally { cancelled = true } }
                client.post(path) { admin(); contentType(ContentType.Application.Json); setBody("{}") }
                withContext(Dispatchers.Default) { withTimeout(10_000) { started.await() } }
            }
            assertTrue(cancelled, "$path: the research was running when the server stopped")
            assertFalse(log.problems.isNotEmpty(), "$path: ${log.problems}")
        }
    }
}
