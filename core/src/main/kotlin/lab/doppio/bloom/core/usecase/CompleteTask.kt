package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.SequenceRepository
import lab.doppio.bloom.core.port.SimulatedSendRepository

/** A LinkedIn or phone task done by hand moves its sequence to the next step. In a simulated sequence, the step is only skipped. */
class CompleteTask(
    private val draftRepo: DraftRepository,
    private val sequenceRepo: SequenceRepository,
    private val contactRepo: ContactRepository,
    private val eventRepo: EventRepository,
    private val simulations: SimulatedSendRepository,
) {
    enum class Result { DONE, SKIPPED, NOT_FOUND, NOT_A_PENDING_TASK }

    suspend operator fun invoke(draftId: Long): Result {
        val draft = draftRepo.draft(draftId) ?: return Result.NOT_FOUND
        if (draft.status != DraftStatus.APPROVED || draft.channel == Channel.EMAIL) return Result.NOT_A_PENDING_TASK
        // Nobody was contacted: the note would mention an email this person never received
        if (simulations.isSimulated(draft.enrollmentId)) {
            return if (simulations.recordSimulated(draft, mailbox = null)) Result.SKIPPED else Result.NOT_A_PENDING_TASK
        }
        if (!draftRepo.decideDraft(draftId, DraftStatus.TASK_DONE, from = setOf(DraftStatus.APPROVED))) return Result.NOT_A_PENDING_TASK
        sequenceRepo.advance(draft.enrollmentId, draft.stepIndex + 1)
        val e = sequenceRepo.enrollment(draft.enrollmentId)
        val c = e?.let { contactRepo.contact(it.contactId) }
        eventRepo.logEvent(EventType.taskDone(draft.channel), c?.accountId, c?.id, draftId)
        return Result.DONE
    }
}
