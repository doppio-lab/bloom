package lab.doppio.bloom.core.port

import java.time.Instant
import java.time.LocalDate
import lab.doppio.bloom.core.model.ReplyIntent

/** What decides whether a paused sequence may go on. */
data class LastReply(val intent: ReplyIntent, val followUpOn: LocalDate?, val receivedAt: Instant)

/** Inbound replies and the suppression list (opt-outs, by address or by "@domain"). */
interface ReplyRepository {
    suspend fun saveReply(
        enrollmentId: Long?, from: String, subject: String?, body: String, intent: ReplyIntent,
        confidence: Double, followUpOn: LocalDate?, summary: String, receivedAt: Instant, inboundKey: String? = null,
    ): Long

    /** True when this inbound email was already recorded (see [saveReply]'s inboundKey). */
    suspend fun replyRecorded(inboundKey: String): Boolean

    /** The latest reply to this enrollment, or from this address when the reply was matched by its sender alone. */
    suspend fun lastReply(enrollmentId: Long, email: String?): LastReply?

    suspend fun openReplies(): List<ReplyRow>

    suspend fun countOpenReplies(): Long

    suspend fun markReplyHandled(id: Long)

    /** RGPD : blanks the text of replies older than [lab.doppio.bloom.core.model.Retention.REPLY_BODY_DAYS], keeping intent and summary. [now] defaults to the clock. */
    suspend fun purgeOldReplyBodies(now: Instant? = null): Int

    suspend fun isSuppressed(email: String): Boolean

    suspend fun suppress(value: String, reason: String)
}
