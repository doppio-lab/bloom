package lab.doppio.bloom.core.usecase

import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.discovery.CompanyNames
import lab.doppio.bloom.core.discovery.Targeting
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.OfficerRepository
import lab.doppio.bloom.core.port.OfficerRow
import lab.doppio.bloom.core.port.SequenceRepository
import lab.doppio.bloom.core.scoring.ScoreTiers

@Serializable data class PeopleSearch(val role: String, val url: String)
@Serializable data class ToComplete(
    val row: AccountRow, val offer: Offer, val roles: List<String>, val why: String,
    val searches: List<PeopleSearch>, val facts: List<Fact>,
    /** What the recent low-rated App Store reviews say: one fact per theme, then the reviews worth quoting. */
    val issues: List<Fact> = emptyList(),
)
@Serializable data class BookContact(val contact: Contact, /** "sequence", "email" (email known, no sequence) or "no-email". */ val status: String,
    /** A LinkedIn search the user opens to find the person, only while the profile is unknown. */
    val linkedinSearchUrl: String? = null,
)
@Serializable data class BookEntry(
    val accountId: Long, val name: String, val score: Int, val source: String, val offer: Offer, val why: String,
    val contacts: List<BookContact>, val officers: List<OfficerRow>, val searches: List<PeopleSearch>,
    val appStoreUrl: String? = null,
    /** Website of the account, without the protocol. */
    val domain: String? = null,
    /** Facts the account shows, 0 when none. */
    val factCount: Int = 0,
)

/** Accounts above the display threshold, or that already have a contact, with the people known for each. */
class ContactBook(
    private val accountRepo: AccountRepository,
    private val contactRepo: ContactRepository,
    private val officerRepo: OfficerRepository,
    private val sequenceRepo: SequenceRepository,
    private val factRepo: FactRepository,
) {
    suspend operator fun invoke(): List<BookEntry> {
        val contacts = contactRepo.contactsByAccount()
        val officers = officerRepo.officersByAccount()
        val enrolled = sequenceRepo.activeEnrollments().map { it.contactId }.toSet()
        val factCounts = factRepo.factCounts()
        val entries = mutableListOf<BookEntry>()
        for (row in accountRepo.accountsByScore(Limits.ALL_ACCOUNTS)) {
            if (entries.size == Limits.CONTACT_BOOK_ENTRIES) break
            val id = row.account.id
            val dossier = factRepo.dossier(id)
            // An account the researcher found no offer for is left out, unless someone already put a contact on it
            if (id !in contacts && (row.score < ScoreTiers.NURTURE || dossier?.noFit == true)) continue
            val offer = dossier?.offer ?: row.recommendedOffer ?: Offer.DISCOVERY
            val persona = Targeting.personaFor(offer)
            val known = contacts[id].orEmpty()
            val knownNames = known.map { CompanyNames.normalize(it.fullName) }.toSet()
            entries += BookEntry(
                accountId = id, name = row.account.name, score = row.score, source = row.account.source, offer = offer, why = persona.why,
                contacts = known.map { c ->
                    BookContact(c, if (c.id in enrolled) "sequence" else if (c.email != null) "email" else "no-email", Targeting.linkedinSearchUrl(c, row.account.name))
                },
                officers = officers[id].orEmpty().filter { CompanyNames.normalize(it.fullName) !in knownNames },
                searches = persona.roles.map { PeopleSearch(it, Targeting.linkedinSearchUrl(it, row.account.name)) },
                appStoreUrl = row.appStoreUrl, domain = row.account.domain, factCount = factCounts[id] ?: 0,
            )
        }
        return entries
    }
}
