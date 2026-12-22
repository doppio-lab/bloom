package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResolveFailedSendTest {
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val events = FakeEventRepository()
    private val enrollment = sequences.addEnrollment(contacts.add().id)
    private val failed = drafts.add(enrollment.id, DraftStatus.FAILED)
    private val resolve = ResolveFailedSend(drafts, sequences, contacts, events, clockAt(WEDNESDAY_MORNING))

    @Test
    fun `un email retrouvé dans les envois compte comme envoyé`() = runTest {
        assertEquals(ResolveFailedSend.Result.DONE, resolve(failed.id, FailedSendOutcome.SENT))
        assertEquals(DraftStatus.SENT, drafts.status(failed.id))
        assertEquals(listOf(EventType.EMAIL_SENT), events.types)
    }

    @Test
    fun `un email jamais parti retourne dans la file`() = runTest {
        assertEquals(ResolveFailedSend.Result.DONE, resolve(failed.id, FailedSendOutcome.RETRY))
        assertEquals(DraftStatus.APPROVED, drafts.status(failed.id))
        assertTrue(events.types.isEmpty())
    }

    @Test
    fun `il ne repart pas si la personne a répondu entre-temps`() = runTest {
        sequences.setEnrollmentStatus(enrollment.id, EnrollmentStatus.REPLIED)
        assertEquals(ResolveFailedSend.Result.SEQUENCE_OVER, resolve(failed.id, FailedSendOutcome.RETRY))
        assertEquals(DraftStatus.FAILED, drafts.status(failed.id))
    }

    @Test
    fun `arrêter la séquence rejette l'email`() = runTest {
        assertEquals(ResolveFailedSend.Result.DONE, resolve(failed.id, FailedSendOutcome.STOP))
        assertEquals(DraftStatus.REJECTED, drafts.status(failed.id))
        assertEquals(EnrollmentStatus.STOPPED_MANUAL, sequences.status(enrollment.id))
    }

    @Test
    fun `un email qui n'est plus en échec ne change pas`() = runTest {
        val sent = drafts.add(enrollment.id, DraftStatus.SENT)
        FailedSendOutcome.entries.forEach { assertEquals(ResolveFailedSend.Result.NOT_FAILED, resolve(sent.id, it), it.name) }
        assertEquals(DraftStatus.SENT, drafts.status(sent.id))
        assertEquals(EnrollmentStatus.ACTIVE, sequences.status(enrollment.id))
        assertEquals(ResolveFailedSend.Result.NOT_FOUND, resolve(99, FailedSendOutcome.SENT))
    }
}
