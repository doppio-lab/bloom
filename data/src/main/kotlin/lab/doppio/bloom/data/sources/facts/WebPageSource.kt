package lab.doppio.bloom.data.sources.facts

import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.model.fact
import lab.doppio.bloom.core.port.WebLink
import lab.doppio.bloom.core.port.WebPage
import lab.doppio.bloom.core.port.WebPages
import lab.doppio.bloom.data.sources.FactTemplates
import lab.doppio.bloom.data.sources.http.Fetched
import lab.doppio.bloom.data.sources.http.PublicFetch
import lab.doppio.bloom.data.sources.http.RateLimiter
import lab.doppio.bloom.data.sources.http.TEXT_CONTENT_TYPES
import lab.doppio.bloom.data.sources.http.XML_CONTENT_TYPES
import lab.doppio.bloom.data.sources.http.systemResolver
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser

/**
 * Pages web publiques de l'entreprise (site, page carrières, blog tech), read through [PublicFetch]: the domain comes
 * from outside sources, so only public addresses are called.
 */
class WebPageSource(
    http: HttpClient,
    private val clock: Clock = Clock.systemDefaultZone(),
    resolve: (String) -> List<InetAddress> = systemResolver,
) : WebPages {
    private val pages = PublicFetch(http, resolve)
    private val limiter = RateLimiter(MIN_INTERVAL, clock)

    private companion object {
        val MIN_INTERVAL: Duration = Duration.ofSeconds(1)

        /** Files of a sitemap index that are read: a large site splits its articles over dozens of them. */
        const val MAX_SITEMAP_FILES = 3
        const val LINK_LABEL_CHARS = 80
    }

    /** Renvoie le texte visible d'une page, tronqué, et ses liens. Le fait créé contient l'URL finale, après redirection. */
    override suspend fun read(accountId: AccountId, url: String, maxChars: Int): WebPage? {
        val page = fetch(url, TEXT_CONTENT_TYPES) ?: return null
        val doc = Jsoup.parse(page.body, page.url)
        // Read before the menus are removed: that is where the links to the careers page and the blog are
        val links = links(doc, page.url)
        doc.select("script, style, nav, footer, noscript, svg").remove()
        val title = doc.title().ifBlank { page.url }
        val text = doc.body().text().take(maxChars)
        val f = fact(accountId, FactKind.WEB_PAGE, FactTemplates.webPage(title), page.url, excerpt = text.take(Limits.FACT_EXCERPT_CHARS), at = clock.instant())
        return WebPage(f, text, links)
    }

    override suspend fun sitemap(domain: String): List<String> {
        val root = sitemapFile("https://$domain/sitemap.xml") ?: return emptyList()
        // An index lists other files: one level is followed, never an index inside an index
        val files = root.select("sitemap > loc").map { it.text().trim() }.take(MAX_SITEMAP_FILES).mapNotNull { sitemapFile(it) }
        return (listOf(root) + files).flatMap { file -> file.select("url > loc").map { it.text().trim() } }.distinct()
    }

    private suspend fun sitemapFile(url: String): Document? = fetch(url, XML_CONTENT_TYPES)?.let { Jsoup.parse(it.body, it.url, Parser.xmlParser()) }

    /** Null on an error page (404, 5xx) as on a transport error: neither is the company's page. */
    private suspend fun fetch(url: String, accepted: List<ContentType>): Fetched? = try {
        limiter.run { pages.fetch(url, accepted) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The web addresses the page links to, each once, without the page itself. */
    private fun links(doc: Document, pageUrl: String): List<WebLink> = doc.select("a[href]").mapNotNull { a ->
        val url = a.absUrl("href").substringBefore('#')
        if (!url.startsWith("https://") && !url.startsWith("http://") || url == pageUrl) return@mapNotNull null
        WebLink(a.text().ifBlank { a.attr("aria-label") }.trim().take(LINK_LABEL_CHARS), url)
    }.distinctBy { it.url }
}
