package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.port.SequenceRepository

/**
 * Puts a sequence paused by an out-of-office message back on its way once the person is back. The next email is still
 * reviewed by a human. Any other last reply, or none, keeps the sequence paused: somebody answered.
 */
class ResumePausedSequences(
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val replyRepo: ReplyRepository,
    private val policy: SendingPolicy,
    private val clock: Clock,
) {
    /** [waiting]: contacts whose latest message could not be classified yet. Returns how many sequences go on. */
    suspend operator fun invoke(waiting: Set<ContactId> = emptySet(), now: Instant = clock.instant()): Int {
        val zone = ZoneId.of(policy.timezone)
        val today = now.atZone(zone).toLocalDate()
        var resumed = 0
        for (e in sequenceRepo.pausedEnrollments()) {
            if (e.contactId in waiting) continue
            val email = contactRepo.contact(e.contactId)?.email
            if (email != null && replyRepo.isSuppressed(email)) continue
            val last = replyRepo.lastReply(e.id, email)?.takeIf { it.intent == ReplyIntent.OUT_OF_OFFICE } ?: continue
            val back = last.followUpOn ?: last.receivedAt.plus(DEFAULT_ABSENCE_DAYS, ChronoUnit.DAYS).atZone(zone).toLocalDate()
            if (today < back) continue
            sequenceRepo.setEnrollmentStatus(e.id, EnrollmentStatus.ACTIVE)
            resumed++
        }
        return resumed
    }

    private companion object {
        /** Absence assumed when the message gives no return date. */
        const val DEFAULT_ABSENCE_DAYS = 14L
    }
}
