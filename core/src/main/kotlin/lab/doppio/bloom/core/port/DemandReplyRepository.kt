package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyAttempt
import lab.doppio.bloom.core.model.DemandReplyOutcome

/** A demand with what Bloom knows about its reply. */
data class DemandRow(
    val demand: Demand,
    val reply: DemandReply? = null,
    val attempt: DemandReplyAttempt = DemandReplyAttempt(),
    /** Set once the platform said the project no longer takes offers. */
    val closure: DemandClosure? = null,
    /** When the page of the project was read, successfully or not. */
    val pageReadAt: Instant? = null,
)

/** The replies prepared for marketplace demands, and the state of their preparation. */
interface DemandReplyRepository {
    /** Demands that were not dismissed, newest first. */
    suspend fun demandRows(limit: Int = 30): List<DemandRow>

    /** Null when the demand is unknown or was dismissed. */
    suspend fun demandRow(key: String): DemandRow?

    /** Stores the reply, replacing the previous one, and forgets the failed tries. */
    suspend fun saveReply(reply: DemandReply)

    /** Remembers a try that left no reply. [counts] is false when the try must not use up an automatic attempt. */
    suspend fun recordAttempt(key: String, outcome: DemandReplyOutcome, error: String?, counts: Boolean, at: Instant)

    suspend fun markPageRead(key: String, at: Instant)

    suspend fun markClosed(key: String, closure: DemandClosure, at: Instant)
}
