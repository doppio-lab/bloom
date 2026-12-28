package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.LinkedinProfile
import lab.doppio.bloom.core.port.ContactRepository

/** The LinkedIn profile of a contact, pasted by the user who found it. A blank address removes the one known. */
class SetContactLinkedin(private val contactRepo: ContactRepository) {
    enum class Result { SAVED, REMOVED, NOT_FOUND }

    suspend operator fun invoke(contactId: ContactId, url: String): Result {
        contactRepo.contact(contactId) ?: return Result.NOT_FOUND
        val profile = LinkedinProfile.orNull(url)
        contactRepo.updateContactLinkedin(contactId, profile)
        return if (profile == null) Result.REMOVED else Result.SAVED
    }
}
