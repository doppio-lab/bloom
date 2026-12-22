package lab.doppio.bloom.core.usecase

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.LastReply
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class ResumePausedSequencesTest {
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val replies = FakeReplyRepository()
    private val contact = contacts.add()
    private val paused = sequences.addEnrollment(contact.id, EnrollmentStatus.PAUSED, nextStep = 1)
    private val resume = ResumePausedSequences(sequences, contacts, replies, SendingPolicy(), clockAt(WEDNESDAY_MORNING))

    private fun lastReply(intent: ReplyIntent, back: String?, daysAgo: Long = 3) {
        replies.last[contact.email!!] = LastReply(intent, back?.let(LocalDate::parse), WEDNESDAY_MORNING.minus(daysAgo, ChronoUnit.DAYS))
    }

    @Test
    fun `la séquence reprend le jour du retour, pas avant`() = runTest {
        lastReply(ReplyIntent.OUT_OF_OFFICE, "2026-11-05")
        assertEquals(0, resume())
        lastReply(ReplyIntent.OUT_OF_OFFICE, "2026-11-04")
        assertEquals(1, resume())
        assertEquals(EnrollmentStatus.ACTIVE, sequences.status(paused.id))
    }

    @Test
    fun `sans date de retour, elle attend deux semaines`() = runTest {
        lastReply(ReplyIntent.OUT_OF_OFFICE, null, daysAgo = 13)
        assertEquals(0, resume())
        lastReply(ReplyIntent.OUT_OF_OFFICE, null, daysAgo = 14)
        assertEquals(1, resume())
    }

    @Test
    fun `seule une absence fait reprendre, jamais une vraie réponse ni une réponse inconnue`() = runTest {
        assertEquals(0, resume())
        lastReply(ReplyIntent.NOT_NOW, "2026-11-01")
        assertEquals(0, resume())
        assertEquals(EnrollmentStatus.PAUSED, sequences.status(paused.id))
    }

    @Test
    fun `une personne qui s'est opposée n'est jamais reprise`() = runTest {
        lastReply(ReplyIntent.OUT_OF_OFFICE, "2026-11-01")
        replies.suppressed[contact.email!!] = "opposition"
        assertEquals(0, resume())
    }
}
