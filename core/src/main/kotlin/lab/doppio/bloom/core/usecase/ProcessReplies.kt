package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.InboundMail
import lab.doppio.bloom.core.model.ReplyClassification
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.model.ReplyReceivedPayload
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.Inbox
import lab.doppio.bloom.core.port.ReplyClassifier
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.port.SequenceRepository
import lab.doppio.bloom.core.sequence.SequenceEngine
import org.slf4j.LoggerFactory

/**
 * Reads the inbox, classifies each reply, stops the sequences of the contact and records opt-outs and bounces.
 * Each message is marked seen only once processed. One that fails stays unread and is retried at the
 * next pass; one already recorded (marking it seen failed last time) is skipped.
 *
 * Mail that has nothing to do with prospecting (unknown sender, no reference to an email Bloom sent) is left alone:
 * not read by the model, not stored, still unread for its owner.
 */
class ProcessReplies(
    private val inbox: Inbox,
    private val classifier: ReplyClassifier,
    private val replyRepo: ReplyRepository,
    private val draftRepo: DraftRepository,
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val eventRepo: EventRepository,
    private val stop: StopContactSequences,
    private val resumePaused: ResumePausedSequences,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    suspend operator fun invoke() {
        val processed = mutableMapOf<String, MutableList<Long>>()
        val foreign = mutableMapOf<String, MutableList<Long>>()
        // People whose message could not be read to the end: their sequences stay paused
        val waiting = mutableSetOf<ContactId>()
        for (mail in inbox.poll()) {
            try {
                val ours = replyRepo.replyRecorded(mail.key) || process(mail, waiting)
                (if (ours) processed else foreign).getOrPut(mail.mailbox) { mutableListOf() } += mail.uid
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Réponse non traitée, relue à la prochaine passe : ${mail.key}", e)
            }
        }
        processed.forEach { (mailbox, uids) ->
            runCatching { inbox.markSeen(mailbox, uids) }.onFailure { log.warn("Impossible de marquer lus les messages de $mailbox", it) }
        }
        foreign.forEach { (mailbox, uids) -> inbox.skip(mailbox, uids) }
        val resumed = resumePaused(waiting)
        if (resumed > 0) log.info("$resumed séquence(s) reprise(s) après une absence")
    }

    /** Returns false when the message is not ours to read. */
    private suspend fun process(mail: InboundMail, waiting: MutableSet<ContactId>): Boolean {
        val enrollmentId = mail.inReplyTo.firstNotNullOfOrNull { draftRepo.enrollmentByMessageId(it) }
        val enrolled = enrollmentId?.let { sequenceRepo.enrollment(it) }?.let { contactRepo.contact(it.contactId) }
        // Un rebond vient du serveur de messagerie : le contact est celui de l'email d'origine
        val contact = if (mail.isBounce) enrolled else contactRepo.contactByEmail(mail.from) ?: enrolled
        // The mailto of the List-Unsubscribe header: it may come from an alias, so it counts even from an unknown sender
        val asksToUnsubscribe = mail.subject?.trim().equals(UNSUBSCRIBE_SUBJECT, ignoreCase = true)
        if (contact == null && enrollmentId == null && !mail.isBounce && !asksToUnsubscribe) return false

        // Paused before the model is called: if it is down, no follow-up goes to a person who already answered
        contact?.let { waiting += it.id; stop(it.id, EnrollmentStatus.PAUSED) }
        val accountId = contact?.accountId
        val result = when {
            mail.isBounce -> ReplyClassification(ReplyIntent.BOUNCE, 1.0, null, null, UseCaseMessages.BOUNCE_SUMMARY, null)
            asksToUnsubscribe -> ReplyClassification(ReplyIntent.UNSUBSCRIBE, 1.0, null, null, UseCaseMessages.UNSUBSCRIBE_MAIL_SUMMARY, null)
            else -> classifier.classify(mail.subject, mail.body, accountId)
        }

        // Arrêt de toutes les séquences du contact, quelle que soit l'intention
        contact?.let { stop(it.id, SequenceEngine.onReply(result.intent)) }
        when (result.intent) {
            // Both addresses: a person who answers from an alias does not want the original one contacted either
            ReplyIntent.UNSUBSCRIBE -> setOfNotNull(mail.from.lowercase(), contact?.email?.lowercase())
                .forEach { replyRepo.suppress(it, UseCaseMessages.suppressedByReply(result.summary)) }
            ReplyIntent.BOUNCE -> contact?.email?.let { replyRepo.suppress(it, UseCaseMessages.SUPPRESSED_BOUNCE) }
            else -> {}
        }
        if (!mail.isBounce) contact?.let { contactRepo.markInbound(it.id) }

        // Enregistrée en dernier : si une étape plus haut échoue, le message sera retraité en entier
        replyRepo.saveReply(enrollmentId, mail.from, mail.subject, mail.body, result.intent, result.confidence, result.followUpOn,
            result.summary, mail.receivedAt, inboundKey = mail.key)
        contact?.let { waiting -= it.id }
        when (result.intent) {
            ReplyIntent.UNSUBSCRIBE -> eventRepo.logEvent(EventType.UNSUBSCRIBED, accountId, contact?.id)
            ReplyIntent.BOUNCE -> eventRepo.logEvent(EventType.BOUNCED, accountId, contact?.id)
            ReplyIntent.INTERESTED, ReplyIntent.MEETING_REQUEST, ReplyIntent.REFERRAL -> eventRepo.logEvent(EventType.REPLY_POSITIVE, accountId, contact?.id)
            else -> {}
        }
        eventRepo.logEvent(EventType.REPLY_RECEIVED, accountId, contact?.id, payload = ReplyReceivedPayload(result.intent).toJson())
        return true
    }

    private companion object {
        /** Subject of the mailto in the List-Unsubscribe header of every email sent. */
        const val UNSUBSCRIBE_SUBJECT = "unsubscribe"
    }
}
