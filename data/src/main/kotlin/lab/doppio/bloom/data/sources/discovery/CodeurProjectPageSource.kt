package lab.doppio.bloom.data.sources.discovery

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandPage
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.port.DemandPages
import lab.doppio.bloom.data.sources.http.RateLimiter
import org.jsoup.Jsoup

/**
 * Codeur.com: the public page of one project, read to know what the client wrote and whether the project still
 * takes offers. The feed gives neither.
 *
 * Off by default. Codeur's legal notice forbids automated requests without its authorisation, so this source is
 * bound only when the owner turned it on. It stays as light as a person opening the page: the address exactly as
 * the feed gave it (robots.txt disallows query strings), one request per call, no retry, no redirect followed,
 * and a pause between two reads.
 */
class CodeurProjectPageSource(http: HttpClient, clock: Clock = Clock.systemDefaultZone()) : DemandPages {
    // A removed project answers with a redirect to a marketing page: following it would read the wrong page
    private val http = http.config { followRedirects = false }
    private val limiter = RateLimiter(Duration.ofSeconds(SECONDS_BETWEEN_READS), clock)

    override suspend fun read(demand: Demand): DemandPageResult {
        val projectId = projectUrl.matchEntire(demand.url)?.groupValues?.get(1) ?: return DemandPageResult.Unreadable(UNEXPECTED_ADDRESS)
        return try {
            limiter.run {
                val response = http.get(demand.url)
                val status = response.status.value
                when {
                    status in REDIRECTS -> {
                        val target = response.headers[HttpHeaders.Location].orEmpty()
                        when {
                            // A project whose title changed moves to a new address and is still there
                            "/projects/$projectId-" in target -> DemandPageResult.Unreadable(MOVED)
                            // A removed project is sent for good to another page of the site. A temporary redirect
                            // (sign-in, maintenance) or another host says nothing about the project: not a closure
                            status in PERMANENT && onSameSite(target) -> DemandPageResult.Gone
                            else -> DemandPageResult.Unreadable(REDIRECTED)
                        }
                    }
                    status in GONE -> DemandPageResult.Gone
                    !response.status.isSuccess() -> DemandPageResult.Unreadable("HTTP $status")
                    else -> CodeurProjectPageParser.parse(response.bodyAsText())?.let { DemandPageResult.Read(it) }
                        ?: DemandPageResult.Unreadable(UNEXPECTED_LAYOUT)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DemandPageResult.Unreadable(e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        /** Only the address of a project, with no query string, ever reaches the network. */
        private val projectUrl = Regex("""https://www\.codeur\.com/projects/(\d+)-[a-z0-9-]+""")
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val PERMANENT = setOf(301, 308)

        private fun onSameSite(target: String) = target.startsWith("https://www.codeur.com/") || (target.startsWith("/") && !target.startsWith("//"))
        private val GONE = setOf(404, 410)

        /** Pause between two page reads. */
        const val SECONDS_BETWEEN_READS = 10L

        const val UNEXPECTED_ADDRESS = "adresse de projet inattendue"
        const val UNEXPECTED_LAYOUT = "mise en page inattendue"
        const val MOVED = "le projet a changé d'adresse"
        const val REDIRECTED = "redirection inattendue"
    }
}

/**
 * Pure reading of a project page, tested on a saved page. Anchored on what a reader sees (the heading, the
 * description block, the tooltips "Budget indicatif" and "Nombre d'offres"), not on styling classes. Fails closed:
 * a page that is not in the expected layout gives null, never a guess.
 */
internal object CodeurProjectPageParser {
    private val statuses = listOf(
        "ouvert" to DemandPageStatus.OPEN,
        "en travail" to DemandPageStatus.IN_PROGRESS,
        "fermé" to DemandPageStatus.CLOSED,
    )
    private val count = Regex("""\d+""")
    private val LISTS = setOf("ul", "ol")

    /** Below this share of the visible text, the block by block reading lost something. */
    private const val KEPT_SHARE = 0.9

    fun parse(html: String): DemandPage? {
        val doc = Jsoup.parse(html)
        val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val content = doc.selectFirst("div.project-description div.content") ?: return null
        // Every block of the description, in order: paragraphs, headings, list items, and text left outside a tag.
        // If that misses part of what a reader sees, the whole text is taken instead: never a shortened request.
        val blocks = listOf(content.ownText()) + content.children().flatMap { el ->
            if (el.tagName() in LISTS) el.children().map { "- " + it.text() } else listOf(el.text())
        }
        val whole = content.text().trim()
        val description = blocks.map { it.trim() }.filter { it.isNotEmpty() && it != "-" }.joinToString("\n\n")
            .takeIf { it.length >= whole.length * KEPT_SHARE } ?: whole
        // The status is the first item of the line that also holds the budget and the number of offers
        val line = doc.selectFirst("span[title=\"Budget indicatif\"]")?.parent() ?: return null
        val shown = line.children().firstOrNull()?.text()?.trim()?.lowercase() ?: return null
        val status = statuses.firstOrNull { shown.startsWith(it.first) }?.second ?: return null
        val offers = doc.selectFirst("span[title=\"Nombre d'offres\"]")?.text()?.let { count.find(it)?.value?.toIntOrNull() }
        return DemandPage(title, description, status, offers)
    }
}
