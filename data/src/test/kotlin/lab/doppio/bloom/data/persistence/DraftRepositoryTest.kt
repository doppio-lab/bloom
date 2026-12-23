package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.Persona
import lab.doppio.bloom.core.sequence.DefaultSequences
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.account.ExposedAccountRepository
import lab.doppio.bloom.data.persistence.contact.ExposedContactRepository
import lab.doppio.bloom.data.persistence.draft.ExposedDraftRepository
import lab.doppio.bloom.data.persistence.sequence.ExposedSequenceRepository
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DraftRepositoryTest {
    private val accounts = ExposedAccountRepository()
    private val contacts = ExposedContactRepository()
    private val sequences = ExposedSequenceRepository()
    private val drafts = ExposedDraftRepository()

    private suspend fun nextToSend(now: Instant? = null) = drafts.dueToSend(now).firstOrNull()

    @BeforeTest
    fun clean() = TestDatabase.reset()

    private suspend fun approvedDraft(step: Int = 0, name: String = "Velomoov"): Draft {
        sequences.ensureSequences(DefaultSequences.all())
        val accountId = accounts.upsertAccount(Account(name = name))
        val contactId = contacts.addContact(Contact(accountId = accountId, fullName = "Alex Martin", role = "CTO", persona = Persona.CTO, email = "alex@$name.fr", dataSource = "test"))
        val enrollmentId = sequences.enroll(contactId, sequences.all().first().id)
        val draft = Draft(enrollmentId = enrollmentId, stepIndex = step, channel = Channel.EMAIL, subject = "Objet", body = "Corps",
            citedFactIds = emptyList(), referenceUsed = null, rationale = "test", status = DraftStatus.APPROVED)
        return draft.copy(id = drafts.createDraft(draft))
    }

    @Test
    fun `un brouillon réservé ne peut pas être réservé une seconde fois`() = runTest {
        val d = approvedDraft()
        assertTrue(drafts.claimForSending(d.id, "<a@x>", "me@x"))
        assertFalse(drafts.claimForSending(d.id, "<b@x>", "me@x"))
        assertNull(nextToSend())
    }

    @Test
    fun `un envoi réussi passe le brouillon en SENT et avance la séquence`() = runTest {
        val d = approvedDraft()
        drafts.claimForSending(d.id, "<a@x>", "me@x")
        drafts.recordSent(d, threadMessageId = "<a@x>")

        assertEquals(DraftStatus.SENT, drafts.draft(d.id)!!.status)
        val e = sequences.enrollment(d.enrollmentId)!!
        assertEquals(1, e.nextStep)
        assertEquals("<a@x>", sequences.threadMessageId(e.id))
        assertEquals(e.id, drafts.enrollmentByMessageId("<a@x>"))
    }

    @Test
    fun `après un redémarrage, un envoi interrompu n'est jamais renvoyé`() = runTest {
        val d = approvedDraft()
        drafts.claimForSending(d.id, "<a@x>", "me@x")

        assertEquals(1, drafts.reconcileInterruptedSends())
        assertEquals(DraftStatus.FAILED, drafts.draft(d.id)!!.status)
        assertNull(nextToSend())
        // The error a human reads in the review queue
        val lastError = org.jetbrains.exposed.v1.jdbc.transactions.transaction {
            lab.doppio.bloom.data.persistence.draft.DraftsTable.selectAll().single()[lab.doppio.bloom.data.persistence.draft.DraftsTable.lastError]
        }
        assertEquals("Interrompu pendant l'envoi : vérifier la boîte d'envoi avant de relancer", lastError)
    }

    @Test
    fun `un refus SMTP laisse passer les autres emails puis abandonne après trois essais`() = runTest {
        val now = Instant.parse("2026-10-13T08:00:00Z")
        val bad = approvedDraft(name = "Alpha")
        val good = approvedDraft(name = "Beta")

        drafts.claimForSending(bad.id, "<1@x>", "me@x")
        assertEquals(DraftStatus.APPROVED, drafts.recordSendFailure(bad.id, "550 mailbox unavailable", now))
        assertEquals(good.id, nextToSend(now)?.id, "the failing draft waits, the next one goes out")
        assertEquals(bad.id, nextToSend(now.plus(16, ChronoUnit.MINUTES))?.id)

        drafts.claimForSending(bad.id, "<2@x>", "me@x")
        assertEquals(DraftStatus.APPROVED, drafts.recordSendFailure(bad.id, "550", now))
        drafts.claimForSending(bad.id, "<3@x>", "me@x")
        assertEquals(DraftStatus.FAILED, drafts.recordSendFailure(bad.id, "550", now))
    }

    @Test
    fun `un brouillon approuvé la veille ne part pas avant son jour`() = runTest {
        val now = Instant.parse("2026-10-13T08:00:00Z")
        val d = approvedDraft()
        assertEquals(d.id, nextToSend(now)?.id, "no send_after: the queue order alone decides")

        drafts.setSendAfter(d.id, now.plus(1, ChronoUnit.DAYS))
        assertNull(nextToSend(now))
        assertEquals(d.id, nextToSend(now.plus(1, ChronoUnit.DAYS))?.id)
    }

    @Test
    fun `une étape ne peut avoir qu'un brouillon ouvert`() = runTest {
        val d = approvedDraft()
        assertFailsWith<Exception> { drafts.createDraft(d.copy(id = 0, status = DraftStatus.PENDING_REVIEW)) }
        assertTrue(drafts.hasOpenDraft(d.enrollmentId, d.stepIndex))
    }

    @Test
    fun `décider avec une correction humaine marque le brouillon comme édité et garde le texte corrigé`() = runTest {
        val d = approvedDraft()
        val pending = drafts.createDraft(d.copy(id = 0, stepIndex = 1, status = DraftStatus.PENDING_REVIEW))

        drafts.decideDraft(pending, DraftStatus.APPROVED, editedSubject = "Nouvel objet", editedBody = "Nouveau corps")

        val decided = drafts.draft(pending)!!
        assertEquals(DraftStatus.APPROVED, decided.status)
        assertEquals("Nouvel objet", decided.subject)
        assertEquals("Nouveau corps", decided.body)
    }

    @Test
    fun `décider sans correction laisse le texte et ne marque pas le brouillon comme édité`() = runTest {
        val d = approvedDraft()
        val pending = drafts.createDraft(d.copy(id = 0, stepIndex = 1, status = DraftStatus.PENDING_REVIEW))

        drafts.decideDraft(pending, DraftStatus.APPROVED)

        assertEquals("Corps", drafts.draft(pending)!!.body)
        drafts.claimForSending(pending, "<p@x>", "me@x")
        drafts.recordSent(drafts.draft(pending)!!, "<p@x>")
        assertTrue(drafts.humanEditedExamples().isEmpty(), "only human edits become style examples")
    }

    @Test
    fun `un envoi incertain est abandonné tout de suite et garde son Message-ID`() = runTest {
        val d = approvedDraft()
        drafts.claimForSending(d.id, "<perdu@x>", "me@x")
        assertEquals(DraftStatus.FAILED, drafts.recordSendFailure(d.id, "Read timed out", maxAttempts = 1))
        assertNull(nextToSend())
        assertEquals(d.enrollmentId, drafts.enrollmentByMessageId("<perdu@x>"))
    }

    @Test
    fun `un brouillon en cours d'envoi ou envoyé ne change plus de décision`() = runTest {
        val d = approvedDraft()
        drafts.claimForSending(d.id, "<a@x>", "me@x")
        assertFalse(drafts.decideDraft(d.id, DraftStatus.REJECTED))
        drafts.recordSent(d, "<a@x>")
        assertFalse(drafts.decideDraft(d.id, DraftStatus.REJECTED))
        assertEquals(DraftStatus.SENT, drafts.draft(d.id)!!.status)
    }

    @Test
    fun `la boîte d'une inscription est celle de son dernier email parti`() = runTest {
        val d = approvedDraft()
        assertNull(drafts.mailboxOf(d.enrollmentId))
        drafts.claimForSending(d.id, "<a@x>", "me@x")
        assertNull(drafts.mailboxOf(d.enrollmentId), "not sent yet")
        drafts.recordSent(d, "<a@x>")
        assertEquals("me@x", drafts.mailboxOf(d.enrollmentId))
    }

    @Test
    fun `un envoi en échec confirmé parti avance la séquence dans le même fil`() = runTest {
        val d = approvedDraft()
        assertFalse(drafts.confirmSent(d), "only a failed send is confirmed by hand")
        drafts.claimForSending(d.id, "<perdu@x>", "me@x")
        drafts.recordSendFailure(d.id, "Read timed out", maxAttempts = 1)
        assertTrue(drafts.confirmSent(d))
        assertEquals(DraftStatus.SENT, drafts.draft(d.id)!!.status)
        assertEquals(1, sequences.enrollment(d.enrollmentId)!!.nextStep)
        assertEquals("<perdu@x>", sequences.threadMessageId(d.enrollmentId))
    }

    @Test
    fun `un envoi en échec relancé repart avec tous ses essais`() = runTest {
        val d = approvedDraft()
        assertFalse(drafts.requeueFailed(d.id))
        drafts.claimForSending(d.id, "<perdu@x>", "me@x")
        drafts.recordSendFailure(d.id, "Read timed out", maxAttempts = 1)
        assertTrue(drafts.requeueFailed(d.id))
        assertEquals(d.id, nextToSend()?.id)
        drafts.claimForSending(d.id, "<b@x>", "me@x")
        assertEquals(DraftStatus.APPROVED, drafts.recordSendFailure(d.id, "550"), "first of three attempts again")
    }
}
