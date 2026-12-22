package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.ReplyRepository

/**
 * The user records an opposition received outside email (phone, LinkedIn, in person). Same effect as the unsubscribe
 * link: the address is suppressed for good and every running sequence stops.
 */
class OpposeContact(
    private val contactRepo: ContactRepository,
    private val replyRepo: ReplyRepository,
    private val eventRepo: EventRepository,
    private val stop: StopContactSequences,
) {
    enum class Result { DONE, NOT_FOUND, NO_EMAIL }

    suspend operator fun invoke(contactId: ContactId): Result {
        val contact = contactRepo.contact(contactId) ?: return Result.NOT_FOUND
        // The opposition list is keyed by address: without one nothing would stop a later enrollment
        val email = contact.email ?: return Result.NO_EMAIL
        replyRepo.suppress(email, UseCaseMessages.SUPPRESSED_BY_HAND)
        stop(contact.id, EnrollmentStatus.STOPPED_UNSUBSCRIBE)
        eventRepo.logEvent(EventType.UNSUBSCRIBED, contact.accountId, contact.id)
        return Result.DONE
    }
}
