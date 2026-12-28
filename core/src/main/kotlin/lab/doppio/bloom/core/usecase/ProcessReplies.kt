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
import java.time.Clock

/**
 * Reads the inbox, classifies each reply, stops the sequences of the contact and records opt-outs and bounces.
 * Each message is marked seen only once processed. One the model cannot read stays unread and is tried again later, a
 * few times, then recorded for a person to read ([ReplyReader]); one that fails for another reason is retried at the
 * next pass; one already recorded (marking it seen failed last time) is skipped.
 *
 * Mail that has nothing to do with prospecting (unknown sender, no reference to an email Bloom sent) is left alone:
 * not read by the model, not stored, still unread for its owner.
 */
class ProcessReplies(
    private val inbox: Inbox,
    classifier: ReplyClassifier,
    private val replyRepo: ReplyRepository,
    private val draftRepo: DraftRepository,
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val eventRepo: EventRepository,
    private val stop: StopContactSequences,
    private val resumePaused: ResumePausedSequences,
    clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val reader = ReplyReader(classifier, clock)

    /**
     * Who wrote each message not recorded yet, by message key: their sequences stay paused. Kept from one pass to the
     * next, so a mailbox that does not answer for a while does not make them resume.
     */
    private val waiting = mutableMapOf<String, ContactId>()

    private enum class Outcome { RECORDED, FOREIGN, WAITING }

    suspend operator fun invoke() {
        val processed = mutableMapOf<String, MutableList<Long>>()
        val foreign = mutableMapOf<String, MutableList<Long>>()
        for (mail in inbox.poll()) {
            try {
                val outcome = if (replyRepo.replyRecorded(mail.key)) Outcome.RECORDED else process(mail)
                when (outcome) {
                    Outcome.RECORDED -> {
                        waiting -= mail.key
                        reader.forget(mail.key)
                        processed.getOrPut(mail.mailbox) { mutableListOf() } += mail.uid
                    }
                    Outcome.FOREIGN -> foreign.getOrPut(mail.mailbox) { mutableListOf() } += mail.uid
                    Outcome.WAITING -> {}
                }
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
        val resumed = resumePaused(waiting.values.toSet())
        if (resumed > 0) log.info("$resumed séquence(s) reprise(s) après une absence")
    }

    /** FOREIGN when the message is not ours to read, WAITING when the model has not managed to read it yet. */
    private suspend fun process(mail: InboundMail): Outcome {
        val enrollmentId = mail.inReplyTo.firstNotNullOfOrNull { draftRepo.enrollmentByMessageId(it) }
        val enrolled = enrollmentId?.let { sequenceRepo.enrollment(it) }?.let { contactRepo.contact(it.contactId) }
        // Un rebond vient du serveur de messagerie : le contact est celui de l'email d'origine
        val contact = if (mail.isBounce) enrolled else contactRepo.contactByEmail(mail.from) ?: enrolled
        // The mailto of the List-Unsubscribe header: it may come from an alias, so it counts even from an unknown sender
        val asksToUnsubscribe = mail.subject?.trim().equals(UNSUBSCRIBE_SUBJECT, ignoreCase = true)
        if (contact == null && enrollmentId == null && !mail.isBounce && !asksToUnsubscribe) return Outcome.FOREIGN

        // Paused before the model is called: if it is down, no follow-up goes to a person who already answered
        contact?.let { waiting[mail.key] = it.id; stop(it.id, EnrollmentStatus.PAUSED) }
        val accountId = contact?.accountId
        val result = when {
            mail.isBounce -> ReplyClassification(ReplyIntent.BOUNCE, 1.0, null, null, UseCaseMessages.BOUNCE_SUMMARY, null)
            asksToUnsubscribe -> ReplyClassification(ReplyIntent.UNSUBSCRIBE, 1.0, null, null, UseCaseMessages.UNSUBSCRIBE_MAIL_SUMMARY, null)
            else -> reader.read(mail, accountId) ?: return Outcome.WAITING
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
        when (result.intent) {
            ReplyIntent.UNSUBSCRIBE -> eventRepo.logEvent(EventType.UNSUBSCRIBED, accountId, contact?.id)
            ReplyIntent.BOUNCE -> eventRepo.logEvent(EventType.BOUNCED, accountId, contact?.id)
            ReplyIntent.INTERESTED, ReplyIntent.MEETING_REQUEST, ReplyIntent.REFERRAL -> eventRepo.logEvent(EventType.REPLY_POSITIVE, accountId, contact?.id)
            else -> {}
        }
        eventRepo.logEvent(EventType.REPLY_RECEIVED, accountId, contact?.id, payload = ReplyReceivedPayload(result.intent).toJson())
        return Outcome.RECORDED
    }

    private companion object {
        /** Subject of the mailto in the List-Unsubscribe header of every email sent. */
        const val UNSUBSCRIBE_SUBJECT = "unsubscribe"
    }
}
