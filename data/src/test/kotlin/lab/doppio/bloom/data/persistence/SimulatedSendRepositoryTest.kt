package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.Persona
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.port.SendingModeRepository
import lab.doppio.bloom.core.sequence.DefaultSequences
import lab.doppio.bloom.core.usecase.SwitchSendingMode
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.account.ExposedAccountRepository
import lab.doppio.bloom.data.persistence.contact.ExposedContactRepository
import lab.doppio.bloom.data.persistence.draft.ExposedDraftRepository
import lab.doppio.bloom.data.persistence.draft.ExposedSendingModeRepository
import lab.doppio.bloom.data.persistence.draft.ExposedSimulatedSendRepository
import lab.doppio.bloom.data.persistence.sequence.ExposedSequenceRepository
import java.time.Clock
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimulatedSendRepositoryTest {
    private val accounts = ExposedAccountRepository()
    private val contacts = ExposedContactRepository()
    private val sequences = ExposedSequenceRepository()
    private val drafts = ExposedDraftRepository()
    private val simulations = ExposedSimulatedSendRepository()
    private val modes = ExposedSendingModeRepository()
    private val now = Instant.parse("2026-11-04T09:00:00Z")

    @BeforeTest
    fun clean() = TestDatabase.reset()

    private suspend fun draft(name: String = "Velomoov", status: DraftStatus = DraftStatus.APPROVED, step: Int = 0, channel: Channel = Channel.EMAIL, enrollment: Long? = null): Draft {
        val enrollmentId = enrollment ?: run {
            sequences.ensureSequences(DefaultSequences.all())
            val accountId = accounts.upsertAccount(Account(name = name))
            val contactId = contacts.addContact(Contact(accountId = accountId, fullName = "Alex Martin", role = "CTO", persona = Persona.CTO, email = "alex@$name.fr", dataSource = "test"))
            sequences.enroll(contactId, sequences.all().first().id)
        }
        val d = Draft(enrollmentId = enrollmentId, stepIndex = step, channel = channel, subject = "Objet", body = "Corps", citedFactIds = emptyList(), referenceUsed = null, rationale = "test", status = status)
        return d.copy(id = drafts.createDraft(d))
    }

    private suspend fun send(d: Draft) { drafts.claimForSending(d.id, "<a@x>", "me@x"); drafts.recordSent(d, "<a@x>", now) }

    @Test
    fun `une simulation avance la séquence sans laisser de trace d'envoi`() = runTest {
        val d = draft()
        assertTrue(simulations.recordSimulated(d, "me@x", now))

        assertEquals(DraftStatus.SIMULATED, drafts.draft(d.id)!!.status)
        val e = sequences.enrollment(d.enrollmentId)!!
        assertEquals(1, e.nextStep)
        assertEquals(now, Instant.parse(e.lastActionAt!!))
        assertNull(sequences.threadMessageId(e.id))
        assertNull(drafts.mailboxOf(e.id), "no real email left")
        assertEquals("me@x", simulations.simulatedMailboxOf(e.id))
        assertTrue(simulations.isSimulated(e.id))
        assertEquals(setOf(e.id), simulations.simulatedEnrollmentIds())
        assertTrue(drafts.hasOpenDraft(e.id, 0), "the step is not drafted again")
    }

    @Test
    fun `une étape déjà décidée autrement n'est pas simulée`() = runTest {
        val d = draft()
        drafts.decideDraft(d.id, DraftStatus.REJECTED)
        assertFalse(simulations.recordSimulated(d, "me@x", now))
        assertEquals(DraftStatus.REJECTED, drafts.draft(d.id)!!.status)
        assertEquals(0, sequences.enrollment(d.enrollmentId)!!.nextStep)
        assertFalse(simulations.isSimulated(d.enrollmentId))
    }

    @Test
    fun `les plafonds des vrais envois et des simulations sont séparés`() = runTest {
        val before = now.minusSeconds(60)
        simulations.recordSimulated(draft("Alpha"), "me@x", now)
        assertEquals(1, simulations.simulatedTodayBy("me@x", before))
        assertEquals(now, simulations.lastSimulatedAt("me@x"))
        assertEquals(0, drafts.sentTodayBy("me@x", before))
        assertNull(drafts.lastSentAt("me@x"))

        send(draft("Beta"))
        assertEquals(1, simulations.simulatedTodayBy("me@x", before))
        assertEquals(1, drafts.sentTodayBy("me@x", before))
        assertEquals(0, simulations.simulatedTodayBy("me@x", now.plusSeconds(1)))
        assertEquals(0, simulations.simulatedTodayBy("autre@x", before))
    }

    @Test
    fun `une correction humaine sert d'exemple même si l'email a été simulé`() = runTest {
        val d = draft(status = DraftStatus.PENDING_REVIEW)
        drafts.decideDraft(d.id, DraftStatus.APPROVED, editedBody = "Corrigé")
        simulations.recordSimulated(d, "me@x", now)
        assertEquals(listOf("Corrigé"), drafts.humanEditedExamples().map { it.body })
    }

    @Test
    fun `passer en réel ferme les séquences simulées et rejette leurs brouillons ouverts`() = runTest {
        suspend fun simulated(name: String, status: EnrollmentStatus): Long {
            val d = draft(name)
            simulations.recordSimulated(d, "me@x", now)
            sequences.setEnrollmentStatus(d.enrollmentId, status)
            return d.enrollmentId
        }
        val closed = listOf(EnrollmentStatus.ACTIVE, EnrollmentStatus.PAUSED, EnrollmentStatus.COMPLETED).map { simulated(it.name, it) }
        val optedOut = simulated("Oppose", EnrollmentStatus.STOPPED_UNSUBSCRIBE)
        val note = draft(step = 1, channel = Channel.LINKEDIN, enrollment = closed[0])
        val followUp = draft(step = 1, status = DraftStatus.PENDING_REVIEW, enrollment = closed[1])
        val real = draft("Reel").also { send(it) }
        val untouched = draft("Neuf")

        assertEquals(3, simulations.closeSimulatedSequences())

        assertTrue(closed.all { sequences.enrollment(it)!!.status == EnrollmentStatus.STOPPED_SIMULATION })
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.enrollment(optedOut)!!.status)
        assertEquals(EnrollmentStatus.ACTIVE, sequences.enrollment(real.enrollmentId)!!.status)
        assertEquals(listOf(DraftStatus.REJECTED, DraftStatus.REJECTED), listOf(note, followUp).map { drafts.draft(it.id)!!.status })
        assertEquals(DraftStatus.APPROVED, drafts.draft(untouched.id)!!.status)
        // Their contacts can be started again, the others count as already contacted
        val contactsOf = { id: Long -> kotlinx.coroutines.runBlocking { sequences.enrollment(id)!!.contactId } }
        assertEquals(closed.map(contactsOf).toSet(), simulations.closedContactIds())
        assertEquals(listOf(optedOut, real.enrollmentId, untouched.enrollmentId).map(contactsOf).toSet(), sequences.enrolledContactIds())
        assertEquals(0, simulations.closeSimulatedSequences(), "nothing left to close")
    }

    @Test
    fun `passer en réel renvoie en validation les emails approuvés, pas les tâches`() = runTest {
        val email = draft("Email")
        drafts.claimForSending(email.id, "<a@x>", "me@x")
        drafts.recordSendFailure(email.id, "550", now)
        val note = draft("Note", channel = Channel.LINKEDIN)
        val sent = draft("Envoye").also { send(it) }

        assertEquals(1, simulations.reopenApprovedEmails())

        assertEquals(DraftStatus.PENDING_REVIEW, drafts.draft(email.id)!!.status)
        assertEquals(DraftStatus.APPROVED, drafts.draft(note.id)!!.status)
        assertEquals(DraftStatus.SENT, drafts.draft(sent.id)!!.status)
        drafts.decideDraft(email.id, DraftStatus.APPROVED)
        assertEquals(email.id, drafts.dueToSend(now).single().id, "approved again, it leaves without waiting for an old retry")
    }

    @Test
    fun `le mode est retenu avec la date de son dernier changement`() = runTest {
        assertEquals(SendingModeState(SendingMode.TEST, null), modes.current(), "nothing recorded yet")
        modes.record(SendingMode.REAL, now)
        assertEquals(SendingModeState(SendingMode.REAL, now), modes.current())
        modes.record(SendingMode.TEST, now.plusSeconds(60))
        assertEquals(SendingModeState(SendingMode.TEST, now.plusSeconds(60)), modes.current())
    }

    @Test
    fun `un brouillon stocké porte sa date de création`() = runTest {
        assertNotNull(drafts.draft(draft().id)!!.createdAt)
    }

    @Test
    fun `un passage en réel qui échoue ne laisse rien à moitié fait`() = runTest {
        val simulated = draft("Simule").also { simulations.recordSimulated(it, "me@x", now) }
        val approved = draft("Approuve")
        val failing = object : SendingModeRepository by modes {
            override suspend fun record(mode: SendingMode, since: Instant) = error("base coupée")
        }
        fun goLive(modes: SendingModeRepository) = SwitchSendingMode(modes, simulations, ExposedTransactions(), Clock.systemUTC(), dryRun = false)

        assertFailsWith<IllegalStateException> { goLive(failing)() }
        assertEquals(EnrollmentStatus.ACTIVE, sequences.enrollment(simulated.enrollmentId)!!.status)
        assertEquals(DraftStatus.APPROVED, drafts.draft(approved.id)!!.status)
        assertEquals(SendingMode.TEST, modes.current().mode)

        assertEquals(SwitchSendingMode.Switched(1, 1), goLive(modes)(), "the next try does it all")
        assertEquals(SendingMode.REAL, modes.current().mode)
        assertNull(goLive(modes)())
    }
}
