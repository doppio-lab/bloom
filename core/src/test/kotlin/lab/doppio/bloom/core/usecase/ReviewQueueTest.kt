package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.port.AccountRow
import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewQueueTest {
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val modes = FakeSendingModeRepository()
    private val accounts = FakeAccountRepository(listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null)))
    private val queue = ReviewQueue(drafts, sequences, contacts, accounts, FakeFactRepository(), modes)

    private val enrollment = sequences.addEnrollment(contacts.add().id)
    private val old = drafts.add(enrollment.id, DraftStatus.PENDING_REVIEW, createdAt = WEDNESDAY_MORNING.minusSeconds(1))
    private val recent = drafts.add(enrollment.id, DraftStatus.PENDING_REVIEW, step = 1, createdAt = WEDNESDAY_MORNING)

    private suspend fun flagged() = queue().filter { it.fromTestMode }.map { it.draft.id }

    @Test
    fun `en réel, un brouillon écrit avant le passage en réel est signalé`() = runTest {
        modes.state = SendingModeState(SendingMode.REAL, WEDNESDAY_MORNING)
        assertEquals(listOf(old.id), flagged())
        assertEquals(listOf(old.id, recent.id), queue().map { it.draft.id }, "both are still to review")
    }

    @Test
    fun `en mode test, ou quand le mode n'a jamais changé, rien n'est signalé`() = runTest {
        assertEquals(emptyList(), flagged())
        modes.state = SendingModeState(SendingMode.TEST, WEDNESDAY_MORNING)
        assertEquals(emptyList(), flagged())
        modes.state = SendingModeState(SendingMode.REAL, null)
        assertEquals(emptyList(), flagged())
    }
}
