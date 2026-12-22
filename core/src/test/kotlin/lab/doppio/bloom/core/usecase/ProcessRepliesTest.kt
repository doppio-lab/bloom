package lab.doppio.bloom.core.usecase

import java.time.LocalDate
import lab.doppio.bloom.core.port.LastReply
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.ReplyIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProcessRepliesTest {
    private val inbox = FakeInbox()
    private val classifier = FakeClassifier()
    private val replies = FakeReplyRepository()
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val events = FakeEventRepository()
    private val contact = contacts.add()

    private fun process() = ProcessReplies(inbox, classifier, replies, drafts, sequences, contacts, events, StopContactSequences(sequences), ResumePausedSequences(sequences, contacts, replies, lab.doppio.bloom.core.model.SendingPolicy(), clockAt(WEDNESDAY_MORNING)))

    @Test
    fun `a bounce suppresses the contact of the original email, found by its message id`() = runTest {
        val other = contacts.add(email = "bounced@client.test")
        val e = sequences.addEnrollment(other.id)
        drafts.messageIdToEnrollment["<orig@doppio.test>"] = e.id
        inbox.mails = listOf(inbound(1, from = "mailer-daemon@mx.test", bounce = true, inReplyTo = listOf("<orig@doppio.test>")))
        process()()
        assertTrue("bounced@client.test" in replies.suppressed)
        assertEquals(EnrollmentStatus.STOPPED_BOUNCE, sequences.status(e.id))
        assertEquals(listOf(EventType.BOUNCED, EventType.REPLY_RECEIVED), events.types)
        assertEquals(listOf(1L), inbox.seen[mailboxA.address])
    }

    @Test
    fun `an unsubscribe suppresses the sender and stops the sequence`() = runTest {
        val e = sequences.addEnrollment(contact.id)
        classifier.intent = ReplyIntent.UNSUBSCRIBE
        inbox.mails = listOf(inbound(1))
        process()()
        assertTrue(contact.email!! in replies.suppressed)
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.status(e.id))
        assertEquals(listOf(EventType.UNSUBSCRIBED, EventType.REPLY_RECEIVED), events.types)
    }

    @Test
    fun `a reply stops running sequences only, finished ones keep their status`() = runTest {
        val active = sequences.addEnrollment(contact.id, EnrollmentStatus.ACTIVE)
        val paused = sequences.addEnrollment(contact.id, EnrollmentStatus.PAUSED)
        val completed = sequences.addEnrollment(contact.id, EnrollmentStatus.COMPLETED)
        val bounced = sequences.addEnrollment(contact.id, EnrollmentStatus.STOPPED_BOUNCE)
        classifier.intent = ReplyIntent.INTERESTED
        inbox.mails = listOf(inbound(1))
        process()()
        assertEquals(EnrollmentStatus.REPLIED, sequences.status(active.id))
        assertEquals(EnrollmentStatus.REPLIED, sequences.status(paused.id))
        assertEquals(EnrollmentStatus.COMPLETED, sequences.status(completed.id))
        assertEquals(EnrollmentStatus.STOPPED_BOUNCE, sequences.status(bounced.id))
        assertEquals(listOf(EventType.REPLY_POSITIVE, EventType.REPLY_RECEIVED), events.types)
        assertEquals(listOf(contact.id), contacts.inbound)
    }

    @Test
    fun `a message that fails stays unread and nothing is recorded`() = runTest {
        classifier.failure = RuntimeException("llm down")
        inbox.mails = listOf(inbound(1), inbound(2, from = "bounce", bounce = true))
        process()()
        assertEquals(listOf(2L), inbox.seen[mailboxA.address]) // the bounce needs no classifier
        assertEquals(listOf(ReplyIntent.BOUNCE), replies.saved)
    }

    @Test
    fun `a message already recorded is skipped but still marked seen`() = runTest {
        replies.recordedKeys += "<m1@client.test>"
        inbox.mails = listOf(inbound(1))
        process()()
        assertTrue(replies.saved.isEmpty())
        assertEquals(listOf(1L), inbox.seen[mailboxA.address])
    }

    @Test
    fun `un courrier sans rapport avec la prospection reste non lu, sans modèle ni enregistrement`() = runTest {
        classifier.failure = RuntimeException("the model must not be called")
        inbox.mails = listOf(inbound(1, from = "client@ailleurs.test"))
        process()()
        assertTrue(replies.saved.isEmpty())
        assertTrue(events.types.isEmpty())
        assertEquals(null, inbox.seen[mailboxA.address])
    }

    @Test
    fun `une réponse envoyée d'une autre adresse est rattachée par le message d'origine`() = runTest {
        val e = sequences.addEnrollment(contact.id)
        drafts.messageIdToEnrollment["<orig@doppio.test>"] = e.id
        classifier.intent = ReplyIntent.UNSUBSCRIBE
        inbox.mails = listOf(inbound(1, from = "Alias@perso.test", inReplyTo = listOf("<orig@doppio.test>")))
        process()()
        assertEquals(setOf("alias@perso.test", contact.email!!.lowercase()), replies.suppressed.keys)
    }

    @Test
    fun `le mailto de désinscription est honoré sans modèle, même d'un expéditeur inconnu`() = runTest {
        classifier.failure = RuntimeException("the model must not be called")
        inbox.mails = listOf(inbound(1, from = "alias@perso.test").copy(subject = "unsubscribe"))
        process()()
        assertTrue("alias@perso.test" in replies.suppressed)
        assertEquals(listOf(1L), inbox.seen[mailboxA.address])
    }

    @Test
    fun `si le modèle est en panne, la séquence de la personne qui a répondu est déjà en pause`() = runTest {
        val e = sequences.addEnrollment(contact.id)
        classifier.failure = RuntimeException("llm down")
        inbox.mails = listOf(inbound(1))
        process()()
        assertEquals(EnrollmentStatus.PAUSED, sequences.status(e.id))
        classifier.failure = null
        classifier.intent = ReplyIntent.INTERESTED
        process()()
        assertEquals(EnrollmentStatus.REPLIED, sequences.status(e.id))
    }

    @Test
    fun `un courrier sans rapport est laissé de côté pour ne pas être relu`() = runTest {
        inbox.mails = listOf(inbound(1, from = "client@ailleurs.test"), inbound(2))
        process()()
        assertEquals(listOf(1L), inbox.skipped[mailboxA.address])
        assertEquals(listOf(2L), inbox.seen[mailboxA.address])
    }

    @Test
    fun `une séquence en pause pour absence ne reprend pas tant qu'un nouveau message n'est pas classé`() = runTest {
        val e = sequences.addEnrollment(contact.id, EnrollmentStatus.PAUSED)
        replies.last[contact.email!!] = LastReply(ReplyIntent.OUT_OF_OFFICE, LocalDate.parse("2026-11-01"), WEDNESDAY_MORNING)
        classifier.failure = RuntimeException("llm down")
        inbox.mails = listOf(inbound(1))
        process()()
        assertEquals(EnrollmentStatus.PAUSED, sequences.status(e.id))
        inbox.mails = emptyList()
        process()()
        assertEquals(EnrollmentStatus.ACTIVE, sequences.status(e.id))
    }
}
