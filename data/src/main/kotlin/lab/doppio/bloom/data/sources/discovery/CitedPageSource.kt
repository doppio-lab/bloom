package lab.doppio.bloom.data.sources.discovery

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.charset
import io.ktor.http.contentType
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import io.ktor.http.isSuccess
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.discovery.PublicUrls
import lab.doppio.bloom.core.port.CitedPage
import lab.doppio.bloom.core.port.CitedPages
import lab.doppio.bloom.data.sources.http.PublicAddresses
import lab.doppio.bloom.data.sources.http.RateLimiter
import lab.doppio.bloom.data.sources.http.asksFor
import org.jsoup.Jsoup

/**
 * Reads a page that a marketplace request cites. The address was written by a stranger, so nothing is trusted:
 * https only, a public host name with no port and no credentials ([PublicUrls]), a name that resolves to public
 * addresses only, no redirect followed, an HTML answer only. Anything else gives null: the reply is written
 * without that page. The name is resolved again by the HTTP client; this check narrows the door, it does not
 * replace a network that keeps internal services away from this process. The body is read up to
 * [MAX_PAGE_BYTES] and the request ends with the client's timeout.
 */
class CitedPageSource(
    http: HttpClient,
    clock: Clock = Clock.systemDefaultZone(),
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : CitedPages {
    private val http = http.config { followRedirects = false }
    private val limiter = RateLimiter(Duration.ofSeconds(SECONDS_BETWEEN_READS), clock)

    override suspend fun read(url: String, maxChars: Int): CitedPage? {
        if (!PublicUrls.isPublicHttps(url)) return null
        return try {
            val addresses = withContext(Dispatchers.IO) { resolve(PublicUrls.authority(url)) }
            if (!PublicAddresses.allPublic(addresses)) return null
            limiter.run {
                http.prepareGet(url) { asksFor(listOf(ContentType.Text.Html)) }.execute { response ->
                    if (!response.status.isSuccess() || response.contentType()?.match(ContentType.Text.Html) != true) return@execute null
                    // The body is read as it comes and no further than the cap: a server cannot fill the memory
                    val bytes = response.bodyAsChannel().readBuffer(MAX_PAGE_BYTES.toLong()).readByteArray()
                    val doc = Jsoup.parse(String(bytes, response.charset() ?: Charsets.UTF_8), url)
                    doc.select("script, style, nav, footer, noscript, svg").remove()
                    CitedPage(doc.title().trim(), doc.body().text().take(maxChars))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val SECONDS_BETWEEN_READS = 2L

        /** A page is read up to this many bytes, whatever its size. */
        const val MAX_PAGE_BYTES = 1_000_000
    }
}
