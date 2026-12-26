package lab.doppio.bloom.core.model

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class DraftStatus {
    PENDING_REVIEW, APPROVED,
    /** Claimed by the sender: SMTP is being called. Never picked again, even after a crash. */
    SENDING,
    REJECTED, SENT, TASK_DONE,
    /** Test mode (DRY_RUN=true): the step was played, nobody received anything. Never counted as sent. */
    SIMULATED,
    /** Gave up after repeated SMTP errors, or interrupted while sending: a human checks the sent folder. */
    FAILED,
}

@Serializable
data class Draft(
    val id: Long = 0,
    val enrollmentId: Long,
    val stepIndex: Int,
    val channel: Channel,
    val subject: String?,
    val body: String,
    val citedFactIds: List<FactId>,
    val referenceUsed: String?,
    val rationale: String,
    val status: DraftStatus,
    val guardReport: List<String> = emptyList(),
    /** When it was written, once stored. Not part of the API: see DraftView.fromTestMode. */
    @Transient val createdAt: Instant? = null,
)
