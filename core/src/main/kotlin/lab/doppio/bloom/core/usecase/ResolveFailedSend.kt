package lab.doppio.bloom.core.usecase

import java.time.Clock
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.SequenceRepository

/** What a human found in the sent folder about an email whose send failed. */
@Serializable
enum class FailedSendOutcome { SENT, RETRY, STOP }

/**
 * Gets a sequence going again after a failed send. Bloom does not know whether the message left, so only a human
 * decides: it left (the sequence moves on), it did not (it is sent again), or the sequence stops there.
 */
class ResolveFailedSend(
    private val draftRepo: DraftRepository,
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val eventRepo: EventRepository,
    private val clock: Clock,
) {
    enum class Result { DONE, NOT_FOUND, NOT_FAILED, SEQUENCE_OVER }

    suspend operator fun invoke(draftId: Long, outcome: FailedSendOutcome): Result {
        val draft = draftRepo.draft(draftId) ?: return Result.NOT_FOUND
        val enrollment = sequenceRepo.enrollment(draft.enrollmentId) ?: return Result.NOT_FOUND
        val contact = contactRepo.contact(enrollment.contactId)
        val done = when (outcome) {
            FailedSendOutcome.SENT -> draftRepo.confirmSent(draft, clock.instant())
            FailedSendOutcome.RETRY -> {
                // The person answered or opposed prospecting meanwhile: the email would be rejected at the next pass anyway
                if (enrollment.status != EnrollmentStatus.ACTIVE) return Result.SEQUENCE_OVER
                draftRepo.requeueFailed(draftId)
            }
            FailedSendOutcome.STOP -> draftRepo.decideDraft(draftId, DraftStatus.REJECTED, from = setOf(DraftStatus.FAILED))
        }
        if (!done) return Result.NOT_FAILED
        when (outcome) {
            FailedSendOutcome.SENT -> eventRepo.logEvent(EventType.EMAIL_SENT, contact?.accountId, contact?.id, draftId)
            FailedSendOutcome.STOP -> {
                if (enrollment.status == EnrollmentStatus.ACTIVE) sequenceRepo.setEnrollmentStatus(enrollment.id, EnrollmentStatus.STOPPED_MANUAL)
                eventRepo.logEvent(EventType.DRAFT_REJECTED, contact?.accountId, contact?.id, draftId)
            }
            FailedSendOutcome.RETRY -> {}
        }
        return Result.DONE
    }
}
