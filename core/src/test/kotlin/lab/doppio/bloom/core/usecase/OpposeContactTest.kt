package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpposeContactTest {
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val replies = FakeReplyRepository()
    private val events = FakeEventRepository()
    private val oppose = OpposeContact(contacts, replies, events, StopContactSequences(sequences))

    @Test
    fun `une opposition reçue hors email vaut une désinscription`() = runTest {
        val contact = contacts.add()
        val e = sequences.addEnrollment(contact.id)
        assertEquals(OpposeContact.Result.DONE, oppose(contact.id))
        assertEquals("opposition notée à la main", replies.suppressed[contact.email])
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.status(e.id))
        assertEquals(listOf(EventType.UNSUBSCRIBED), events.types)
    }

    @Test
    fun `sans adresse rien n'est noté, pour ne pas laisser croire à une opposition`() = runTest {
        assertEquals(OpposeContact.Result.NO_EMAIL, oppose(contacts.add(email = null).id))
        assertEquals(OpposeContact.Result.NOT_FOUND, oppose(99))
        assertTrue(replies.suppressed.isEmpty() && events.types.isEmpty())
    }
}
