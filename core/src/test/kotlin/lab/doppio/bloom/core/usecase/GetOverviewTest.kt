package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.AccountRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GetOverviewTest {
    private val events = FakeEventRepository()
    private val modes = FakeSendingModeRepository()
    private val accounts = FakeAccountRepository()
    private val overview = GetOverview(
        events, FakeDealRepository(), FakeDraftRepository(), FakeReplyRepository(), accounts, FakeAgentRunRepository(),
        FakeFactRepository(), SendingPolicy(), clockAt(WEDNESDAY_MORNING), dryRun = true, mailboxCount = 1, modes = modes,
    )

    @Test
    fun `les simulations sont comptées à part, jamais comme des envois`() = runTest {
        repeat(3) { events.logEvent(EventType.EMAIL_SIMULATED) }
        events.logEvent(EventType.EMAIL_SENT)
        val o = overview(30)
        assertEquals(3, o.simulated)
        assertEquals(1, o.kpis.sent)
    }

    @Test
    fun `le tableau des comptes donne des raisons lisibles, sans code interne`() = runTest {
        accounts.rows = listOf(AccountRow(Account(10, "Acme"), 44, 12, 22, 10, null, listOf("+22 signal hiring_stuck", "+10 lien chaud : ancien client"), null))
        assertEquals(listOf("+22 recrutement bloqué", "+10 lien existant : ancien client"), overview(30).accounts.single().reasons)
    }

    @Test
    fun `les raisons d'un compte commencent par ses signaux, puis le lien, puis la cible`() = runTest {
        accounts.rows = listOf(AccountRow(Account(10, "Acme"), 86, 16, 50, 10, null, listOf(
            "+12 app mobile en production", "+4 marché France", "+45 signal public_tender", "+22 signal hiring_stuck",
            "Signaux plafonnés à 50 (67 avant plafond)", "+10 lien chaud : ancien client",
        ), null))
        assertEquals(
            listOf(
                "+45 marché public", "+22 recrutement bloqué", "Signaux plafonnés à 50 (67 avant plafond)",
                "+10 lien existant : ancien client", "+12 app mobile en production", "+4 marché France",
            ),
            overview(30).accounts.single().reasons,
        )
    }

    @Test
    fun `la date du dernier changement de mode est donnée quand il y en a eu un`() = runTest {
        assertNull(overview(30).modeSince)
        modes.state = SendingModeState(SendingMode.REAL, WEDNESDAY_MORNING)
        assertEquals("2026-11-04T09:00:00Z", overview(30).modeSince)
    }
}
