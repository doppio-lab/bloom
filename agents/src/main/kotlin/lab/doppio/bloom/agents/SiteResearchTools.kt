package lab.doppio.bloom.agents

import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.discovery.SiteLinks
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.model.fact
import lab.doppio.bloom.core.port.WebLink
import lab.doppio.bloom.core.port.WebPage
import lab.doppio.bloom.core.port.WebPages
import java.time.Clock

/**
 * Outils exposés à l'agent d'exploration. L'agent lit des pages et propose des citations ;
 * le code vérifie qu'elles existent mot pour mot avant d'en faire des faits.
 */
@Described(SiteToolTexts.TOOLS)
class SiteResearchTools(private val accountId: Long, private val domain: String, private val web: WebPages, private val clock: Clock = Clock.systemDefaultZone()) {
    /** The pages read, under the address asked for. Their fact holds the address they came from. */
    private val pages = mutableMapOf<String, WebPage>()
    private var sitemapRead = false
    val recorded = mutableListOf<Fact>()
    val signals = mutableListOf<Signal>()
    private val categories = setOf("STACK", "MOBILE_PROJECT", "HIRING", "AI_USAGE", "APP_ISSUE")

    /** Curly quotes and non-breaking spaces differ between the page and what the model types back: compare without them. */
    private fun plain(text: String) = text
        .replace('\u2019', '\'').replace('\u2018', '\'').replace('\u201C', '"').replace('\u201D', '"')
        .replace('\u00A0', ' ').replace('\u202F', ' ')
        .replace(Regex("\\s+"), " ")

    // https only: the researcher must not be sent to a plain-text page an attacker could tamper with
    internal val sameSite = Regex("^https://([a-z0-9-]+\\.)*${Regex.escape(domain)}(/.*)?$", RegexOption.IGNORE_CASE)

    @Serializable
    private class ReadPage(@Described(SiteToolTexts.READ_PAGE_URL) val url: String)

    @Serializable
    private class RecordQuote(
        @Described(SiteToolTexts.RECORD_QUOTE_URL) val url: String,
        @Described(SiteToolTexts.RECORD_QUOTE_QUOTE) val quote: String,
        @Described(SiteToolTexts.RECORD_QUOTE_MEANING) val meaning: String,
        @Described(SiteToolTexts.RECORD_QUOTE_CATEGORY) val category: String,
    )

    /** The tools as the model sees them. */
    val specs: List<ToolSpec> = listOf(
        ToolSpec.of<ReadPage>("readPage", SiteToolTexts.READ_PAGE) { readPage(it.url) },
        ToolSpec.of<RecordQuote>("recordQuote", SiteToolTexts.RECORD_QUOTE) { recordQuote(it.url, it.quote, it.meaning, it.category) },
    )

    suspend fun readPage(url: String): String {
        if (!sameSite.matches(url)) return SiteToolTexts.offSite(domain)
        if (pages.values.distinctBy { it.fact.sourceUrl }.size >= ResearchLimits.MAX_PAGES && pageAt(url) == null) return SiteToolTexts.pageLimitReached(ResearchLimits.MAX_PAGES)
        val page = web.read(accountId, url) ?: return SiteToolTexts.unreadablePage(url)
        // A redirect can lead anywhere: what another site says is never a fact about this company
        if (!sameSite.matches(page.fact.sourceUrl)) return SiteToolTexts.redirectedAway(domain)
        pages[url] = page
        return SiteToolTexts.pageData(page.fact.sourceUrl, page.text.take(ResearchLimits.PAGE_CHARS), internalLinks(page))
    }

    /** A page already read, by the address asked for or by the one it came from. */
    private fun pageAt(url: String): WebPage? = pages[url] ?: pages.values.firstOrNull { it.fact.sourceUrl == url }

    /** Where to go next: the links of the page, plus, once, the careers and blog pages only the sitemap knows. */
    private suspend fun internalLinks(page: WebPage): List<WebLink> {
        val onPage = SiteLinks.ranked(page.links.filter { sameSite.matches(it.url) }, ResearchLimits.MAX_LINKS)
        if (sitemapRead) return onPage
        sitemapRead = true
        val known = onPage.map { it.url }.toSet() + page.fact.sourceUrl
        val listed = web.sitemap(domain).filter { sameSite.matches(it) && it !in known }
        return onPage + SiteLinks.sections(listed, ResearchLimits.MAX_SITEMAP_LINKS).map { WebLink("", it) }
    }

    fun recordQuote(url: String, quote: String, meaning: String, category: String): String {
        val page = pageAt(url) ?: return SiteToolTexts.READ_FIRST
        val normalized = quote.trim().replace(Regex("\\s+"), " ")
        if (normalized.length !in ResearchLimits.QUOTE_MIN_CHARS..ResearchLimits.QUOTE_MAX_CHARS) {
            return SiteToolTexts.quoteLength(ResearchLimits.QUOTE_MIN_CHARS, ResearchLimits.QUOTE_MAX_CHARS)
        }
        if (!plain(page.text).contains(plain(normalized), ignoreCase = true)) {
            return SiteToolTexts.QUOTE_NOT_FOUND
        }
        val cat = category.uppercase()
        if (cat !in categories) return SiteToolTexts.unknownCategory(categories)
        // The statement is the verbatim quote only: a figure the model adds in [meaning] must never become a
        // sourced fact for the writer and MessageGuard. The meaning stays in the conversation with the model.
        val f = fact(accountId, FactKind.WEB_PAGE, normalized, page.fact.sourceUrl, excerpt = normalized, at = clock.instant())
        recorded += f
        when (cat) {
            "AI_USAGE" -> signals += Signal(accountId, SignalType.AI_ADOPTION, ResearchLimits.AI_USAGE_STRENGTH, clock.instant().toString(), listOf(f.id))
            "MOBILE_PROJECT" -> signals += Signal(accountId, SignalType.PRODUCT_LAUNCH, ResearchLimits.MOBILE_PROJECT_STRENGTH, clock.instant().toString(), listOf(f.id))
            "APP_ISSUE" -> signals += Signal(accountId, SignalType.QUALITY_COMPLAINTS, ResearchLimits.APP_ISSUE_STRENGTH, clock.instant().toString(), listOf(f.id))
        }
        return SiteToolTexts.recorded(f.id, meaning.trim())
    }
}
