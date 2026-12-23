package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus

/** Drafts and LinkedIn tasks, and the send protocol: claim, send, record. A claimed draft is never sent twice. */
interface DraftRepository {
    suspend fun hasOpenDraft(enrollmentId: Long, stepIndex: Int): Boolean

    suspend fun rejectedDrafts(enrollmentId: Long, stepIndex: Int): Int

    suspend fun createDraft(d: Draft): Long

    suspend fun draft(id: Long): Draft?

    suspend fun draftsByStatus(status: DraftStatus, channel: Channel? = null): List<Draft>

    /**
     * Records a decision, only if the draft is still in one of the [from] statuses: a draft being sent or already sent
     * keeps its status. False when it changed meanwhile.
     */
    suspend fun decideDraft(id: Long, status: DraftStatus, editedSubject: String? = null, editedBody: String? = null, from: Set<DraftStatus> = UNDECIDED): Boolean

    /** Exemples de messages corrigés à la main : servent d'exemples de style à l'agent rédacteur. */
    suspend fun humanEditedExamples(limit: Int = 5): List<Draft>

    /** The day the step of a draft is due: approved earlier, it waits for that day. */
    suspend fun setSendAfter(id: Long, sendAfter: Instant)

    /** Approved emails whose day has come and whose retry delay has passed, oldest first. [now] defaults to the clock. */
    suspend fun dueToSend(now: Instant? = null, limit: Int = 50): List<Draft>

    /** Address the last email of this enrollment left from. A follow-up in the same thread must come from it. */
    suspend fun mailboxOf(enrollmentId: Long): String?

    /**
     * Claims an approved draft before SMTP is called, with the Message-ID it will carry. Committed on its own,
     * so a crash during or after the send leaves it SENDING and it is never picked again.
     * False when someone else changed it first (rejected meanwhile, or claimed by another instance).
     */
    suspend fun claimForSending(id: Long, messageId: String, mailbox: String): Boolean

    /** The send went through: the draft is sent and the sequence moves on, in one transaction. */
    suspend fun recordSent(draft: Draft, threadMessageId: String, now: Instant? = null)

    /**
     * The send failed. It goes back to the queue after a growing delay (15, 30 min...) so the
     * other emails keep going out, and becomes FAILED after [maxAttempts]
     * (1 when the message may have left: it is never sent again by itself). A FAILED draft keeps its Message-ID,
     * so a reply still finds its sequence. Returns the new status.
     */
    suspend fun recordSendFailure(id: Long, error: String, now: Instant? = null, maxAttempts: Int = MAX_SEND_ATTEMPTS): DraftStatus

    /**
     * At startup: drafts still SENDING were interrupted mid-send. Whether they left is unknown, so they are
     * never sent again automatically: they become FAILED and a human checks the sent folder.
     */
    suspend fun reconcileInterruptedSends(): Int

    /**
     * A human found a FAILED draft in the sent folder: it counts as sent and the sequence moves on, in one
     * transaction. False when it is not FAILED any more.
     */
    suspend fun confirmSent(draft: Draft, now: Instant? = null): Boolean

    /** A human checked that a FAILED draft never left: it goes back to the queue with a clean slate. False when it is not FAILED any more. */
    suspend fun requeueFailed(id: Long): Boolean

    suspend fun sentTodayBy(mailbox: String, since: Instant): Int

    suspend fun lastSentAt(mailbox: String): Instant?

    suspend fun enrollmentByMessageId(messageId: String): Long?

    companion object {
        /** Statuses of a draft whose fate is still open. */
        val UNDECIDED = setOf(DraftStatus.PENDING_REVIEW, DraftStatus.APPROVED)

        /** SMTP attempts before a draft becomes FAILED. */
        const val MAX_SEND_ATTEMPTS = 3

        /** Retry delay grows by this step per failed attempt (15, 30 min...). */
        const val RETRY_STEP_MINUTES = 15L
    }
}
