package lab.doppio.bloom.data.sources.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.data.sources.discovery.CitedPageSource
import lab.doppio.bloom.data.sources.facts.JobBoardSource
import lab.doppio.bloom.core.usecase.FakePageReadRepository
import lab.doppio.bloom.data.sources.facts.WebPageSource
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a site is asked for. Run on the configuration of the real client: its JSON plugin adds "application/json" to
 * every request, and a site that takes it at its word answers 406 instead of its page.
 */
class AcceptHeaderTest {
    private val resolver: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.216.34")) }

    private val engine = MockEngine { request ->
        when (request.url.encodedPath) {
            "/ancien" -> respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "/nouveau"))
            "/sitemap.xml" -> respond("<sitemapindex><sitemap><loc>https://acme.fr/pages.xml</loc></sitemap></sitemapindex>", headers = headersOf(HttpHeaders.ContentType, "application/xml"))
            else -> respond("<title>Acme</title>", headers = headersOf(HttpHeaders.ContentType, "text/html"))
        }
    }
    private val client = HttpClient(engine) { sourceDefaults() }

    /** The types asked for by each request, in order. */
    private fun accepted(): List<List<String>> =
        engine.requestHistory.map { r -> r.headers.getAll(HttpHeaders.Accept).orEmpty().flatMap { it.split(",") }.map { it.trim() } }

    @Test
    fun `une page est demandée en HTML ou en texte, jamais en JSON, à chaque redirection aussi`() = runTest {
        WebPageSource(client, FakePageReadRepository(), resolve = resolver).read(1, "https://acme.fr/ancien")
        assertEquals(listOf(listOf("text/html", "text/plain"), listOf("text/html", "text/plain")), accepted())
    }

    @Test
    fun `un sitemap et les fichiers de son index sont demandés en XML`() = runTest {
        WebPageSource(client, FakePageReadRepository(), resolve = resolver).sitemap("acme.fr")
        assertEquals(listOf(listOf("application/xml", "text/xml"), listOf("application/xml", "text/xml")), accepted())
    }

    @Test
    fun `le site d'une entreprise est demandé en HTML, l'API de son job board en JSON`() = runTest {
        val boards = JobBoardSource(client, resolve = resolver)
        boards.postings(BoardRef(BoardProvider.GREENHOUSE, "acme"))
        assertEquals(listOf(listOf("application/json")), accepted())
        boards.find("acme.fr")
        assertEquals(setOf(listOf("text/html", "text/plain")), accepted().drop(1).toSet())
    }

    @Test
    fun `une page citée par une demande est demandée en HTML seulement`() = runTest {
        CitedPageSource(client, resolve = resolver).read("https://acme.fr/", 100)
        assertEquals(listOf(listOf("text/html")), accepted())
    }
}
