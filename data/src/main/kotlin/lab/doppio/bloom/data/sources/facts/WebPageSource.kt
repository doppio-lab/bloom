package lab.doppio.bloom.data.sources.facts

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.charset
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import java.net.InetAddress
import java.net.URI
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.model.fact
import lab.doppio.bloom.core.port.WebPages
import lab.doppio.bloom.data.sources.FactTemplates
import lab.doppio.bloom.data.sources.http.PublicAddresses
import lab.doppio.bloom.data.sources.http.RateLimiter
import org.jsoup.Jsoup

/**
 * Pages web publiques de l'entreprise (site, page carrières, blog tech). The domain comes from outside sources and a
 * site can redirect anywhere, so every hop is checked: http(s) on its usual port, a name that resolves to public
 * addresses only. The body is read up to [MAX_PAGE_BYTES].
 */
class WebPageSource(
    http: HttpClient,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : WebPages {
    private val http = http.config { followRedirects = false }
    private val limiter = RateLimiter(MIN_INTERVAL, clock)

    private companion object {
        val MIN_INTERVAL: Duration = Duration.ofSeconds(1)
        const val MAX_PAGE_BYTES = 2_000_000L
        const val MAX_REDIRECTS = 5
        val WEB_PORTS = setOf(-1, 80, 443)
    }

    /** Renvoie le texte visible d'une page, tronqué. Le fait créé contient l'URL exacte lue. */
    override suspend fun read(accountId: AccountId, url: String, maxChars: Int): Pair<Fact, String>? {
        // An error page (404, 5xx) is not the company's page: it gives no fact, like a transport error
        val html = try {
            limiter.run { fetch(url) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val doc = Jsoup.parse(html, url)
        doc.select("script, style, nav, footer, noscript, svg").remove()
        val title = doc.title().ifBlank { url }
        val text = doc.body().text().orEmpty().take(maxChars)
        val f = fact(accountId, FactKind.WEB_PAGE, FactTemplates.webPage(title), url, excerpt = text.take(Limits.FACT_EXCERPT_CHARS), at = clock.instant())
        return f to text
    }

    /** The page at [start], redirects followed by hand so each address is checked before it is called. */
    private suspend fun fetch(start: String): String? {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!isPublic(url)) return null
            val (body, next) = http.prepareGet(url).execute { response ->
                val location = response.headers[HttpHeaders.Location]
                when {
                    response.status.isSuccess() -> {
                        val bytes = response.bodyAsChannel().readBuffer(MAX_PAGE_BYTES).readByteArray()
                        String(bytes, response.charset() ?: Charsets.UTF_8) to null
                    }
                    response.status.value in 300..399 && location != null -> null to URI(url).resolve(location).toString()
                    else -> null to null
                }
            }
            if (body != null) return body
            url = next ?: return null
        }
        return null
    }

    private suspend fun isPublic(url: String): Boolean {
        val uri = URI(url)
        val host = uri.host ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null || uri.port !in WEB_PORTS) return false
        return PublicAddresses.allPublic(withContext(Dispatchers.IO) { resolve(host) })
    }
}
