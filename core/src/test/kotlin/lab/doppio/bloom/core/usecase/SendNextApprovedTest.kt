package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.port.SendRefused
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.SendingPolicy
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SendNextApprovedTest {
    private val policy = SendingPolicy(maxPerMailboxPerDay = 2, minSecondsBetweenSends = 180)
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val replies = FakeReplyRepository()
    private val events = FakeEventRepository()
    private val sender = FakeMailSender()
    private val simulations = FakeSimulatedSendRepository(drafts, sequences)
    private val contact: Contact = contacts.add()
    private val enrollment = sequences.addEnrollment(contact.id)
    private val draft = drafts.add(enrollment.id, DraftStatus.APPROVED, body = "Bonjour [F:abc]")

    private fun send(now: Instant = WEDNESDAY_MORNING, mailboxes: List<lab.doppio.bloom.core.model.Mailbox> = listOf(mailboxA), dryRun: Boolean = false) =
        SendNextApproved(drafts, sequences, contacts, replies, events, sender, simulations, mailboxes, policy, clockAt(now), dryRun)

    @Test
    fun `outside the sending window nothing is sent`() = runTest {
        send(Instant.parse("2026-11-06T09:00:00Z"))() // Friday
        assertTrue(sender.sent.isEmpty())
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id))
    }

    @Test
    fun `a mailbox at its daily quota sends nothing`() = runTest {
        drafts.sentToday[mailboxA.address] = 2
        send()()
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `the next mailbox is used when the first is at its quota`() = runTest {
        drafts.sentToday[mailboxA.address] = 2
        send(mailboxes = listOf(mailboxA, mailboxB))()
        assertEquals(mailboxB, sender.sent.single().mailbox)
    }

    @Test
    fun `the minimum spacing between two sends is respected`() = runTest {
        drafts.lastSent[mailboxA.address] = WEDNESDAY_MORNING.minusSeconds(60)
        send()()
        assertTrue(sender.sent.isEmpty())
        drafts.lastSent[mailboxA.address] = WEDNESDAY_MORNING.minusSeconds(180)
        send()()
        assertEquals(1, sender.sent.size)
    }

    @Test
    fun `a suppressed recipient rejects the draft and stops the sequence`() = runTest {
        replies.suppressed[contact.email!!] = "opposition"
        send()()
        assertTrue(sender.sent.isEmpty())
        assertEquals(DraftStatus.REJECTED, drafts.status(draft.id))
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.status(enrollment.id))
    }

    @Test
    fun `a draft of an enrollment that is no longer active is rejected`() = runTest {
        sequences.setEnrollmentStatus(enrollment.id, EnrollmentStatus.REPLIED)
        send()()
        assertTrue(sender.sent.isEmpty())
        assertEquals(DraftStatus.REJECTED, drafts.status(draft.id))
    }

    @Test
    fun `a lost claim sends nothing`() = runTest {
        drafts.claimWins = false
        send()()
        assertTrue(sender.sent.isEmpty())
        assertTrue(drafts.sent.isEmpty())
        assertTrue(events.events.isEmpty())
    }

    @Test
    fun `an SMTP failure is recorded and nothing is marked sent`() = runTest {
        sender.failure = SendRefused("550 refused")
        send()()
        assertEquals(listOf(draft.id to "550 refused"), drafts.failures)
        assertTrue(drafts.sent.isEmpty())
        assertTrue(events.events.isEmpty())
    }

    @Test
    fun `a draft that fails for good logs EMAIL_FAILED`() = runTest {
        sender.failure = RuntimeException("boom")
        drafts.failureStatus = DraftStatus.FAILED
        send()()
        assertEquals(listOf(EventType.EMAIL_FAILED), events.types)
    }

    @Test
    fun `success records the send with the new message id as thread, citations stripped`() = runTest {
        send()()
        val out = sender.sent.single()
        assertEquals(contact.email, out.to)
        assertEquals(false, "[F:" in out.body)
        assertEquals(null, out.inReplyTo)
        val (recorded, thread) = drafts.sent.single()
        assertEquals(draft.id, recorded.id)
        assertEquals(out.messageId, thread)
        assertEquals(listOf(EventType.EMAIL_SENT), events.types)
    }

    @Test
    fun `a follow-up keeps the thread of the first message`() = runTest {
        sequences.threads[enrollment.id] = "<first@doppio.test>"
        send()()
        assertEquals("<first@doppio.test>", sender.sent.single().inReplyTo)
        assertEquals("<first@doppio.test>", drafts.sent.single().second)
    }

    @Test
    fun `une coupure pendant l'envoi n'est jamais retentée, l'email est peut-être parti`() = runTest {
        sender.failure = java.net.SocketTimeoutException("Read timed out")
        send()()
        assertEquals(DraftStatus.FAILED, drafts.status(draft.id))
        assertEquals("Envoi incertain, vérifier la boîte d'envoi avant de relancer : Read timed out", drafts.failures.single().second)
        assertEquals(listOf(EventType.EMAIL_FAILED), events.types)
    }

    @Test
    fun `une relance part de la boîte du premier email`() = runTest {
        drafts.mailboxes[enrollment.id] = mailboxB.address
        send(mailboxes = listOf(mailboxA, mailboxB))()
        assertEquals(mailboxB, sender.sent.single().mailbox)
    }

    @Test
    fun `une relance attend sa boîte sans retenir les autres emails`() = runTest {
        drafts.mailboxes[enrollment.id] = mailboxB.address
        drafts.sentToday[mailboxB.address] = 2
        val other = drafts.add(sequences.addEnrollment(contacts.add(email = "joe@client.test").id).id, DraftStatus.APPROVED)
        send(mailboxes = listOf(mailboxA, mailboxB))()
        assertEquals(mailboxA to "joe@client.test", sender.sent.single().let { it.mailbox to it.to })
        assertEquals(DraftStatus.SENT, drafts.status(other.id))
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id))
    }

    @Test
    fun `une relance dont la boîte n'est plus configurée part d'une autre`() = runTest {
        drafts.mailboxes[enrollment.id] = "partie@doppio.test"
        send()()
        assertEquals(mailboxA, sender.sent.single().mailbox)
    }

    // --- Test mode ------------------------------------------------------------------------------

    @Test
    fun `en mode test, l'email est simulé, la séquence avance et rien ne part`() = runTest {
        send(dryRun = true)()
        assertTrue(sender.sent.isEmpty())
        assertTrue(drafts.claims.isEmpty(), "no Message-ID, no thread")
        assertTrue(drafts.sent.isEmpty())
        assertEquals(DraftStatus.SIMULATED, drafts.status(draft.id))
        assertEquals(1, sequences.enrollment(enrollment.id)!!.nextStep)
        assertEquals(listOf(EventType.EMAIL_SIMULATED), events.types)
    }

    @Test
    fun `le mode test garde la fenêtre d'envoi et les oppositions`() = runTest {
        send(Instant.parse("2026-11-06T09:00:00Z"), dryRun = true)() // Friday
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id))
        replies.suppressed[contact.email!!] = "opposition"
        send(dryRun = true)()
        assertEquals(DraftStatus.REJECTED, drafts.status(draft.id))
        assertTrue(events.events.isEmpty())
    }

    @Test
    fun `le mode test suit ses propres plafonds, pas ceux des vrais envois`() = runTest {
        drafts.sentToday[mailboxA.address] = 2
        drafts.lastSent[mailboxA.address] = WEDNESDAY_MORNING.minusSeconds(1)
        simulations.simulatedToday[mailboxA.address] = 2
        send(dryRun = true)()
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id), "its own cap is reached")
        simulations.simulatedToday.clear()
        simulations.lastSimulated[mailboxA.address] = WEDNESDAY_MORNING.minusSeconds(60)
        send(dryRun = true)()
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id), "its own spacing is not over")
        simulations.lastSimulated.clear()
        send(dryRun = true)()
        assertEquals(DraftStatus.SIMULATED, drafts.status(draft.id))
    }

    @Test
    fun `les simulations ne comptent pas dans les plafonds des vrais envois`() = runTest {
        simulations.simulatedToday[mailboxA.address] = 2
        simulations.lastSimulated[mailboxA.address] = WEDNESDAY_MORNING
        send()()
        assertEquals(1, sender.sent.size)
    }

    @Test
    fun `en mode test, la relance d'une vraie séquence attend sans retenir les autres emails`() = runTest {
        drafts.mailboxes[enrollment.id] = mailboxA.address // its first email really left
        val other = drafts.add(sequences.addEnrollment(contacts.add(email = "joe@client.test").id).id, DraftStatus.APPROVED)
        send(dryRun = true)()
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id))
        assertEquals(DraftStatus.SIMULATED, drafts.status(other.id))
    }

    @Test
    fun `en mode test, la relance est simulée depuis la boîte du premier email`() = runTest {
        simulations.mailboxes[enrollment.id] = mailboxB.address
        simulations.simulatedToday[mailboxB.address] = 2
        send(mailboxes = listOf(mailboxA, mailboxB), dryRun = true)()
        assertEquals(DraftStatus.APPROVED, drafts.status(draft.id), "it waits for its mailbox")
    }

    @Test
    fun `en réel, rien ne part dans une séquence commencée par une simulation, et elle est close`() = runTest {
        drafts.add(enrollment.id, DraftStatus.SIMULATED)
        send()()
        assertTrue(sender.sent.isEmpty())
        assertEquals(DraftStatus.REJECTED, drafts.status(draft.id))
        assertEquals(EnrollmentStatus.STOPPED_SIMULATION, sequences.status(enrollment.id), "or the planner would write another one")
        assertTrue(events.events.isEmpty())
    }
}
