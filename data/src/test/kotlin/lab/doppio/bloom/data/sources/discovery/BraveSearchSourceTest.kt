package lab.doppio.bloom.data.sources.discovery

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.port.WebResult
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.failure
import lab.doppio.bloom.data.sources.json
import lab.doppio.bloom.data.sources.param
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Brave Search web results, against a response in the documented shape (web.results[].title, url, description). */
class BraveSearchSourceTest {
    private val clock = MutableClock(Instant.parse("2026-11-22T10:00:00Z"))
    private val body = """{"query":{"original":"Resamania API"},"web":{"results":[
        {"title":"API <strong>Resamania</strong>","url":"https://www.resamania.com/api","description":"Une <strong>API</strong> REST pour le planning &amp; les réservations."},
        {"title":"","url":"https://exemple.fr/sans-titre","description":"x"},
        {"title":"Sans adresse","description":"x"},
        {"title":"Deuxième","url":"https://exemple.fr/2","description":""},
        {"title":"Troisième","url":"https://exemple.fr/3","description":"y"}]}}"""

    @Test
    fun `la recherche envoie la clé en en-tête et rend titre, adresse et extrait sans balise`() = runTest {
        val http = MockHttp { json(body) }
        val results = BraveSearchSource(http.client, "clé-test", clock).search("Resamania API", limit = 2)

        val request = http.requests.single()
        assertEquals("https://api.search.brave.com/res/v1/web/search", request.url.toString().substringBefore('?'))
        assertEquals("clé-test", request.headers["X-Subscription-Token"])
        assertEquals(listOf("Resamania API", "2", "FR", "fr"), listOf("q", "count", "country", "search_lang").map { request.param(it) })
        assertEquals(
            listOf(
                WebResult("API Resamania", "https://www.resamania.com/api", "Une API REST pour le planning & les réservations."),
                WebResult("Deuxième", "https://exemple.fr/2", ""),
            ),
            results,
        )
    }

    @Test
    fun `une réponse sans résultat web donne une liste vide, une erreur HTTP remonte avec son code`() = runTest {
        assertEquals(emptyList(), BraveSearchSource(MockHttp { json("""{"query":{}}""") }.client, "k", clock).search("x", 3))
        val quota = assertFailsWith<IllegalStateException> { BraveSearchSource(MockHttp { failure(HttpStatusCode.TooManyRequests) }.client, "k", clock).search("x", 3) }
        assertEquals("Brave Search HTTP 429", quota.message)
    }
}
