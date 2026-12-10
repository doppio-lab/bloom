package lab.doppio.bloom.data.sources.discovery

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.time.Clock
import java.time.Duration
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import lab.doppio.bloom.core.port.WebResult
import lab.doppio.bloom.core.port.WebSearch
import lab.doppio.bloom.data.sources.http.RateLimiter
import lab.doppio.bloom.data.sources.http.sourcesJson
import lab.doppio.bloom.data.sources.http.str
import org.jsoup.Jsoup

/**
 * Brave Search API, web results in French for France. Optional: bound only when BRAVE_SEARCH_API_KEY is set (a
 * paid plan with monthly free credits). Titles and descriptions come with highlighting tags, removed here.
 * The standard plan gives no right to store results: the caller keeps the link of a result, never its text.
 */
class BraveSearchSource(private val http: HttpClient, private val apiKey: String, clock: Clock = Clock.systemDefaultZone()) : WebSearch {
    private val limiter = RateLimiter(Duration.ofSeconds(SECONDS_BETWEEN_SEARCHES), clock)

    override suspend fun search(query: String, limit: Int): List<WebResult> {
        val body = limiter.run {
            val response = http.get(SEARCH_URL) {
                header(TOKEN_HEADER, apiKey)
                header("Accept", "application/json")
                parameter("q", query)
                parameter("count", limit.coerceIn(1, MAX_COUNT))
                parameter("country", "FR")
                parameter("search_lang", "fr")
            }
            if (!response.status.isSuccess()) error("Brave Search HTTP ${response.status.value}")
            response.bodyAsText()
        }
        val results = sourcesJson.parseToJsonElement(body).jsonObject["web"]?.jsonObject?.get("results")?.jsonArray.orEmpty()
        return results.map { it.jsonObject }.mapNotNull { r ->
            WebResult(
                title = plain(r["title"].str()).ifEmpty { return@mapNotNull null },
                url = r["url"].str() ?: return@mapNotNull null,
                snippet = plain(r["description"].str()),
            )
        }.take(limit)
    }

    private fun plain(html: String?): String = html?.let { Jsoup.parse(it).text().trim() }.orEmpty()

    companion object {
        const val SEARCH_URL = "https://api.search.brave.com/res/v1/web/search"
        const val TOKEN_HEADER = "X-Subscription-Token"

        /** The API returns 20 results per page at most. */
        const val MAX_COUNT = 20
        const val SECONDS_BETWEEN_SEARCHES = 1L
    }
}
