package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.Draft

/**
 * The steps played in test mode. Kept apart from [DraftRepository], which only speaks of emails that really left:
 * a sequence is entirely real or entirely simulated, and nothing here ever counts as a send.
 */
interface SimulatedSendRepository {
    /**
     * Plays an approved step: the draft is simulated and the sequence moves on, in one transaction, without a
     * Message-ID or a thread. [mailbox] is null for a manual task. False when the draft is not approved any more.
     */
    suspend fun recordSimulated(draft: Draft, mailbox: String?, now: Instant? = null): Boolean

    suspend fun isSimulated(enrollmentId: Long): Boolean

    /** Every enrollment with a simulated step, whatever its status. */
    suspend fun simulatedEnrollmentIds(): Set<Long>

    /** Contacts with a sequence closed because it was only a simulation. */
    suspend fun closedContactIds(): Set<ContactId>

    suspend fun simulatedTodayBy(mailbox: String, since: Instant): Int

    suspend fun lastSimulatedAt(mailbox: String): Instant?

    /** Address the last simulated email of this enrollment would have left from. */
    suspend fun simulatedMailboxOf(enrollmentId: Long): String?

    /**
     * Going live: closes every simulated sequence that is running, paused or completed, and rejects its open drafts.
     * One that ended for another reason (opt-out, stopped by hand) keeps it. Returns how many were closed.
     */
    suspend fun closeSimulatedSequences(): Int

    /** Going live: approved emails go back to review, they were approved while nothing could leave. Returns how many. */
    suspend fun reopenApprovedEmails(): Int
}
