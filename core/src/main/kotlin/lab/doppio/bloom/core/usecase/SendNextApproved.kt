package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.guard.MessageGuard
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.Mailbox
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.MailSender
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.port.SendRefused
import lab.doppio.bloom.core.port.SequenceRepository
import lab.doppio.bloom.core.port.SimulatedSendRepository
import lab.doppio.bloom.core.sequence.SequenceEngine
import org.slf4j.LoggerFactory

/**
 * Sends at most one approved email per pass: inside the sending window, under the daily cap of a mailbox,
 * after the minimum spacing, to a recipient who has not opted out. The draft is claimed before SMTP is called.
 *
 * In test mode ([dryRun]) the same checks run, on the caps of the simulations, then the step is simulated: no mail server,
 * no Message-ID, no thread. A sequence is entirely real or entirely simulated: a real one waits while in test mode, and
 * nothing leaves in one that began with a simulation.
 */
class SendNextApproved(
    private val draftRepo: DraftRepository,
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val replyRepo: ReplyRepository,
    private val eventRepo: EventRepository,
    private val sender: MailSender,
    private val simulations: SimulatedSendRepository,
    private val mailboxes: List<Mailbox>,
    private val policy: SendingPolicy,
    private val clock: Clock,
    private val dryRun: Boolean,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val zone = ZoneId.of(policy.timezone)

    suspend operator fun invoke(now: Instant = clock.instant()) {
        if (!SequenceEngine.inWindow(now, policy)) return
        val startOfDay = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        // Under its daily cap and past the minimum spacing between two sends
        val available = mailboxes.filter { mb ->
            sentTodayBy(mb.address, startOfDay) < policy.maxPerMailboxPerDay &&
                (lastSentAt(mb.address)?.let { Duration.between(it, now).seconds >= policy.minSecondsBetweenSends } ?: true)
        }
        if (available.isEmpty()) return
        // The oldest draft that has a mailbox: a follow-up waiting for its own does not hold up the others
        val (draft, mailbox) = draftRepo.dueToSend(now).firstNotNullOfOrNull { d -> mailboxFor(d, available)?.let { d to it } } ?: return

        val enrollment = sequenceRepo.enrollment(draft.enrollmentId) ?: run { draftRepo.decideDraft(draft.id, DraftStatus.REJECTED); return }
        if (enrollment.status != EnrollmentStatus.ACTIVE) {
            draftRepo.decideDraft(draft.id, DraftStatus.REJECTED); return
        }
        val contact = contactRepo.contact(enrollment.contactId) ?: run { draftRepo.decideDraft(draft.id, DraftStatus.REJECTED); return }
        val to = contact.email ?: run { draftRepo.decideDraft(draft.id, DraftStatus.REJECTED); return }
        if (replyRepo.isSuppressed(to)) {
            draftRepo.decideDraft(draft.id, DraftStatus.REJECTED)
            sequenceRepo.setEnrollmentStatus(enrollment.id, EnrollmentStatus.STOPPED_UNSUBSCRIBE)
            return
        }

        if (dryRun) {
            simulate(draft, mailbox, contact, now)
            return
        }
        // Closed at the switch to real sending already (SwitchSendingMode): this is the last barrier before the mail server
        if (simulations.isSimulated(enrollment.id)) {
            log.error("Brouillon {} rejeté : sa séquence a commencé par un envoi simulé", draft.id)
            draftRepo.decideDraft(draft.id, DraftStatus.REJECTED)
            sequenceRepo.setEnrollmentStatus(enrollment.id, EnrollmentStatus.STOPPED_SIMULATION)
            return
        }

        // Réservé avant l'appel SMTP : après un crash, ce brouillon ne repart jamais tout seul.
        val messageId = sender.newMessageId(mailbox)
        if (!draftRepo.claimForSending(draft.id, messageId, mailbox.address)) return
        val thread = sequenceRepo.threadMessageId(enrollment.id)
        try {
            sender.send(
                mailbox = mailbox,
                to = to,
                subject = draft.subject.orEmpty(),
                body = MessageGuard.stripCitations(draft.body),
                contactId = contact.id,
                language = contact.language,
                inReplyTo = thread,
                messageId = messageId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only a refusal goes back to the queue. After a timeout or a cut connection the message may have left:
            // sending again could deliver it twice, so a human checks the sent folder.
            val reason = e.message ?: e.javaClass.simpleName
            val status = if (e is SendRefused) {
                draftRepo.recordSendFailure(draft.id, reason, now)
            } else {
                draftRepo.recordSendFailure(draft.id, UseCaseMessages.uncertainSend(reason), now, maxAttempts = 1)
            }
            log.warn("Envoi du brouillon ${draft.id} en échec, statut $status", e)
            if (status == DraftStatus.FAILED) eventRepo.logEvent(EventType.EMAIL_FAILED, contact.accountId, contact.id, draft.id)
            return
        }
        draftRepo.recordSent(draft, threadMessageId = thread ?: messageId, now = now)
        eventRepo.logEvent(EventType.EMAIL_SENT, contact.accountId, contact.id, draft.id)
    }

    private suspend fun simulate(draft: Draft, mailbox: Mailbox, contact: Contact, now: Instant) {
        if (!simulations.recordSimulated(draft, mailbox.address, now)) return
        eventRepo.logEvent(EventType.EMAIL_SIMULATED, contact.accountId, contact.id, draft.id)
        // The id only: the text and the address are in the database, not in the logs
        log.info("[DRY RUN] envoi simulé du brouillon {}", draft.id)
    }

    private suspend fun sentTodayBy(mailbox: String, since: Instant): Int =
        if (dryRun) simulations.simulatedTodayBy(mailbox, since) else draftRepo.sentTodayBy(mailbox, since)

    private suspend fun lastSentAt(mailbox: String): Instant? =
        if (dryRun) simulations.lastSimulatedAt(mailbox) else draftRepo.lastSentAt(mailbox)

    /**
     * A follow-up leaves from the address of the first email, or waits for it: from another one it would look like a
     * stranger answering in the thread. In test mode, one whose first email really left has no mailbox: it waits for real
     * sending to be back. Any mailbox does for a first email, or when that address is no longer configured.
     */
    private suspend fun mailboxFor(draft: Draft, available: List<Mailbox>): Mailbox? {
        val real = draftRepo.mailboxOf(draft.enrollmentId)
        if (dryRun && real != null) return null
        val previous = (if (dryRun) simulations.simulatedMailboxOf(draft.enrollmentId) else real)?.takeIf { address -> mailboxes.any { it.address == address } }
        return if (previous == null) available.firstOrNull() else available.firstOrNull { it.address == previous }
    }
}
