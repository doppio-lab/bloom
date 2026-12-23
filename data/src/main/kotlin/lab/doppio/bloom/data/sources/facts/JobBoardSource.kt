package lab.doppio.bloom.data.sources.facts

import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.core.discovery.HiringRules
import lab.doppio.bloom.core.discovery.JobBoards
import lab.doppio.bloom.core.discovery.Posting
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.model.SourceResult
import lab.doppio.bloom.core.model.fact
import lab.doppio.bloom.data.sources.FactTemplates
import lab.doppio.bloom.data.sources.http.JSON_CONTENT_TYPES
import lab.doppio.bloom.data.sources.http.RateLimiter
import lab.doppio.bloom.data.sources.http.TEXT_CONTENT_TYPES
import lab.doppio.bloom.data.sources.http.PublicFetch
import lab.doppio.bloom.data.sources.http.systemResolver
import lab.doppio.bloom.data.sources.http.sourcesJson
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Hosted job boards (Greenhouse, Lever, Ashby, SmartRecruiters). Their posting APIs are public and need no key, but
 * they are addressed by company, so this enriches accounts we already know instead of finding new ones.
 * What it adds over France Travail: the exact publication date, hence how long a mobile role has been open.
 */
class JobBoardSource(
    client: HttpClient,
    private val clock: Clock = Clock.systemDefaultZone(),
    resolve: (String) -> List<InetAddress> = systemResolver,
) {
    private val http = PublicFetch(client, resolve)
    private val limiter = RateLimiter(MIN_INTERVAL, clock)

    private suspend fun fetch(url: String, accepted: List<ContentType> = TEXT_CONTENT_TYPES): String? = runCatching {
        limiter.run { http.text(url, accepted) }
    }.getOrNull()

    suspend fun postings(ref: BoardRef): List<Posting> {
        val body = fetch(JobBoards.apiUrl(ref), JSON_CONTENT_TYPES) ?: return emptyList()
        return runCatching { JobBoards.parse(ref.provider, sourcesJson.parseToJsonElement(body)) }.getOrDefault(emptyList())
    }

    /**
     * Looks for the board of a company through a link on its own site. Guessing a board name from the
     * domain would be faster but could attach another company's postings to the account, so it is not done.
     */
    suspend fun find(domain: String): BoardRef? {
        (listOf("https://$domain") + CAREERS_PATHS.map { "https://$domain$it" }).forEach { page ->
            fetch(page)?.let { JobBoards.detect(it) }?.let { return it }
        }
        return null
    }

    /** Facts and signals from the mobile postings of a board. Same rules as the France Travail offers. */
    fun result(accountId: AccountId, postings: List<Posting>, now: Instant = clock.instant(), max: Int = MAX_POSTINGS): SourceResult {
        val facts = mutableListOf<Fact>()
        val signals = mutableListOf<Signal>()
        // When more postings than [max] are mobile, the ones in France come first, then those whose place is unknown
        postings.filter { HiringRules.isMobile(it.title) }.sortedBy { franceRank(it) }.take(max).forEach { p ->
            // An age is stated only when the board gives the first publication date
            val age = p.publishedAt?.takeIf { p.dateIsFirstPublication }?.let { Duration.between(it, now).toDays() }
            val f = fact(
                accountId, FactKind.JOB_POSTING,
                FactTemplates.jobOffer(p.title, age),
                p.url,
                excerpt = p.location,
                at = now,
            )
            facts += f
            val observed = HiringRules.observedAt(p.publishedAt?.takeIf { p.dateIsFirstPublication }, now)
            signals += Signal(accountId, SignalType.HIRING_MOBILE, HiringRules.MOBILE_STRENGTH, observed.toString(), listOf(f.id))
            if (HiringRules.mentionsKmp(p.title)) signals += Signal(accountId, SignalType.HIRING_KMP, HiringRules.KMP_STRENGTH, observed.toString(), listOf(f.id))
            HiringRules.stuckStrength(age)?.let { signals += Signal(accountId, SignalType.HIRING_STUCK, it, now.toString(), listOf(f.id)) }
        }
        return SourceResult(facts, signals)
    }

    private fun franceRank(p: Posting): Int = when (p.place?.inFrance) {
        true -> 0
        null -> 1
        false -> 2
    }

    companion object {
        const val KEY = "jobboards"

        /** A known board is searched again, and a missing one looked for again, after this many days. */
        const val REFRESH_AFTER_DAYS = 30L

        /** Mobile postings turned into facts per board: enough to describe the need, not to flood the dossier. */
        private const val MAX_POSTINGS = 5

        /** Pages of a company site where a link to its job board is looked for, after the home page. */
        private val CAREERS_PATHS = listOf("/careers", "/jobs", "/recrutement")
        private val MIN_INTERVAL: Duration = Duration.ofSeconds(1)
    }
}
