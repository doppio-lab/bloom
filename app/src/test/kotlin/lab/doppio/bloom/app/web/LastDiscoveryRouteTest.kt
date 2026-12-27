package lab.doppio.bloom.app.web

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.ApplicationTestBuilder
import lab.doppio.bloom.app.TestPorts
import lab.doppio.bloom.app.admin
import lab.doppio.bloom.app.routeTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.AccountRow
import kotlin.test.Test
import kotlin.test.assertEquals

/** The JSON is written out: its field names are the contract with the page. */
class LastDiscoveryRouteTest {
    private val budget = "LLM_DAILY_TOKEN_BUDGET" to "1000"

    private suspend fun ApplicationTestBuilder.last() = client.get("/api/discovery/last") { admin() }.bodyAsText()

    private fun TestPorts.twoAccountsWaiting() {
        accounts.rows = listOf(1L, 2L).map { AccountRow(Account(it, "Compte $it"), 60, 0, 0, 0, null, emptyList(), null) }
    }

    @Test
    fun `le budget atteint se dit même si aucune découverte n'a jamais tourné`() = routeTest(budget) { ports ->
        ports.twoAccountsWaiting()
        ports.agentRuns.tokensToday = 1_200
        assertEquals(
            """{"ranAt":null,"running":false,"bySource":{},"notes":[],"researchPaused":{"accountsWaiting":2,"tokensUsed":1200,"tokenBudget":1000}}""",
            last(),
        )
    }

    @Test
    fun `le budget atteint accompagne la dernière découverte, et disparaît quand il revient`() = routeTest(budget) { ports ->
        ports.twoAccountsWaiting()
        ports.events.events += EventType.DISCOVERY_RUN to """{"bySource":{"BODACC":3},"notes":["TED : désactivé"]}"""
        val found = """{"ranAt":"2026-11-04T09:00:00Z","running":false,"bySource":{"BODACC":3},"notes":["TED : désactivé"],"researchPaused":"""
        ports.agentRuns.tokensToday = 1_000
        assertEquals(found + """{"accountsWaiting":2,"tokensUsed":1000,"tokenBudget":1000}}""", last())
        ports.agentRuns.tokensToday = 0
        assertEquals(found + "null}", last())
    }

    @Test
    fun `sans limite de tokens, le champ reste vide`() = routeTest { ports ->
        ports.twoAccountsWaiting()
        ports.agentRuns.tokensToday = 50_000_000
        assertEquals("""{"ranAt":null,"running":false,"bySource":{},"notes":[],"researchPaused":null}""", last())
    }
}
