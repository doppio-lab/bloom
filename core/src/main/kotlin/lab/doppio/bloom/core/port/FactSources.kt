package lab.doppio.bloom.core.port

import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.SourceResult
import java.time.Instant

/** App Store facts and signals (rating, release age, review complaints) for a known app. */
interface AppStoreFacts {
    suspend fun analyze(accountId: AccountId, appId: Long, now: Instant): SourceResult
}

/**
 * Google Play facts and signals (rating, last update) for a known package, read from the public store listing.
 * Empty when the page is not recognised: a guess is never returned.
 */
interface PlayStoreFacts {
    suspend fun analyze(accountId: AccountId, packageName: String, now: Instant): SourceResult
}

/** Open mobile job offers of a given company. */
interface JobOfferFacts {
    suspend fun mobileJobs(accountId: AccountId, companyName: String, now: Instant): SourceResult
}

/** Company registry facts (headcount range, NAF code, creation date) for a SIREN. */
interface CompanyRegistryFacts {
    suspend fun facts(accountId: AccountId, siren: String): List<Fact>
}

/** A link found on a page: its absolute address and the words a reader clicks on. */
data class WebLink(val label: String, val url: String)

/** A page as read: the fact that cites it, its visible text cut short, and every link it holds, whatever the site. */
data class WebPage(val fact: Fact, val text: String, val links: List<WebLink> = emptyList())

/** Reads the public pages of a company site. */
interface WebPages {
    /** The visible text and the links of a page. The fact carries the address the text came from, after any redirect. */
    suspend fun read(accountId: AccountId, url: String, maxChars: Int = 6_000): WebPage?

    /** The addresses the sitemap of [domain] lists. Empty when there is none or it cannot be read. */
    suspend fun sitemap(domain: String): List<String>
}
