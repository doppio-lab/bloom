package lab.doppio.bloom.data.sources.http

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.exclude
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.charset
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import java.net.InetAddress
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

internal val TEXT_CONTENT_TYPES = listOf(ContentType.Text.Html, ContentType.Text.Plain)
internal val JSON_CONTENT_TYPES = listOf(ContentType.Application.Json)
internal val XML_CONTENT_TYPES = listOf(ContentType.Application.Xml, ContentType.Text.Xml)

/**
 * Asks the site for [types] and nothing else. The JSON plugin of the client would add "application/json" to them, and
 * a site can answer 406 instead of its page: the plugin is told to stay out of this request.
 */
internal fun HttpRequestBuilder.asksFor(types: List<ContentType>) {
    header(HttpHeaders.Accept, types.joinToString(", "))
    exclude(ContentType.Application.Json)
}

/**
 * What came back from a site: the address reached after the redirects, the last status it answered, and the body.
 * No [body] when the page cannot be used, no [status] when the site was never called.
 */
internal class Fetched(val url: String, val status: Int?, val body: String?)

/** Every address of a host name, from the system resolver. */
internal val systemResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }

/**
 * Reads pages of sites we do not control. Their addresses come from outside sources and a site can redirect anywhere,
 * so every hop is checked before it is called: http(s) on its usual port, a name that resolves to public addresses only.
 */
internal class PublicFetch(client: HttpClient, private val resolve: (String) -> List<InetAddress> = systemResolver) {
    private val http = client.config { followRedirects = false }

    /** The body at [start], when where it came from does not matter. Same rules as [fetch]. */
    suspend fun text(start: String, accepted: List<ContentType> = TEXT_CONTENT_TYPES): String? = fetch(start, accepted).body

    /**
     * The body at [start], read up to [MAX_BODY_BYTES], and its final address. No body when an address is not public, the status is not 2xx, or
     * the Content-Type is none of [accepted]: a PDF or a binary would be parsed as text otherwise.
     */
    suspend fun fetch(start: String, accepted: List<ContentType> = TEXT_CONTENT_TYPES): Fetched {
        var url = start
        var status: Int? = null
        repeat(MAX_REDIRECTS + 1) {
            if (!isPublic(url)) return Fetched(url, status, body = null)
            val (body, next) = http.prepareGet(url) { asksFor(accepted) }.execute { response ->
                status = response.status.value
                val location = response.headers[HttpHeaders.Location]
                val type = response.contentType()
                when {
                    response.status.isSuccess() && type != null && accepted.any(type::match) -> {
                        val bytes = response.bodyAsChannel().readBuffer(MAX_BODY_BYTES).readByteArray()
                        String(bytes, response.charset() ?: Charsets.UTF_8) to null
                    }
                    response.status.value in 300..399 && location != null -> null to URI(url).resolve(location).toString()
                    else -> null to null
                }
            }
            if (body != null) return Fetched(url, status, body)
            url = next ?: return Fetched(url, status, body = null)
        }
        return Fetched(url, status, body = null)
    }

    private suspend fun isPublic(url: String): Boolean {
        val uri = URI(url)
        val host = uri.host ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null || uri.port !in WEB_PORTS) return false
        return PublicAddresses.allPublic(withContext(Dispatchers.IO) { resolve(host) })
    }

    companion object {
        /** Largest body read from a site that is not ours. */
        const val MAX_BODY_BYTES = 2_000_000L
        private const val MAX_REDIRECTS = 5
        private val WEB_PORTS = setOf(-1, 80, 443)
    }
}
