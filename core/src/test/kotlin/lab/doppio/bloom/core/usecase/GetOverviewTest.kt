package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.model.SendingPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GetOverviewTest {
    private val events = FakeEventRepository()
    private val modes = FakeSendingModeRepository()
    private val overview = GetOverview(
        events, FakeDealRepository(), FakeDraftRepository(), FakeReplyRepository(), FakeAccountRepository(), FakeAgentRunRepository(),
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
    fun `la date du dernier changement de mode est donnée quand il y en a eu un`() = runTest {
        assertNull(overview(30).modeSince)
        modes.state = SendingModeState(SendingMode.REAL, WEDNESDAY_MORNING)
        assertEquals("2026-11-04T09:00:00Z", overview(30).modeSince)
    }
}
