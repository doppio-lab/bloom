package lab.doppio.bloom.data.sources.http

import java.net.InetAddress
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.data.sources.facts.JobBoardSource
import lab.doppio.bloom.core.usecase.FakePageReadRepository
import lab.doppio.bloom.data.sources.facts.WebPageSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Names of the tests are public, addresses stay what they are: the network is never asked. */
private val resolver: (String) -> List<InetAddress> = { host ->
    listOf(if (host.first().isDigit() || host == "localhost") InetAddress.getByName(host) else InetAddress.getByName(if (host.endsWith(".internal")) "169.254.169.254" else "93.184.216.34"))
}

class PublicFetchTest {
    private fun client(contentType: String, body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        HttpClient(MockEngine { respond(body, status, headersOf(HttpHeaders.ContentType, contentType)) })

    @Test
    fun `une page de 3 Mo est tronquée à 2 Mo avant d'être lue`() = runTest {
        val html = "<html><body>" + "a".repeat(3 * 1024 * 1024) + "</body></html>"
        val read = WebPageSource(client("text/html; charset=utf-8", html), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr", maxChars = Int.MAX_VALUE)
        assertNotNull(read)
        assertTrue(read.text.length <= 2_000_000, "read ${read.text.length} chars")
        assertTrue(read.text.length >= 2_000_000 - 100, "read ${read.text.length} chars")
    }

    @Test
    fun `seul du texte ou du HTML est lu`() = runTest {
        assertNull(WebPageSource(client("application/pdf", "%PDF-1.4"), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr/plaquette.pdf"))
        assertNull(WebPageSource(client("application/octet-stream", "data"), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr/app.bin"))
        assertNull(WebPageSource(HttpClient(MockEngine { respond("no type") }), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr"), "no content type")
        assertEquals("Page lue : Velomoov", WebPageSource(client("text/html", "<title>Velomoov</title>"), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr")?.fact?.statement)
        assertEquals("plain text", WebPageSource(client("text/plain", "plain text"), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr/robots.txt")?.text)
    }

    @Test
    fun `une page carrières n'est lue que si c'est du HTML, l'API du job board que si c'est du JSON`() = runTest {
        val html = """<a href="https://boards.greenhouse.io/velomoov">Jobs</a>"""
        assertEquals(BoardRef(BoardProvider.GREENHOUSE, "velomoov"), JobBoardSource(client("text/html", html), resolve = resolver).find("velomoov.fr"))
        assertNull(JobBoardSource(client("application/pdf", html), resolve = resolver).find("velomoov.fr"))

        val json = javaClass.getResource("/fixtures/greenhouse.json")!!.readText()
        assertTrue(JobBoardSource(client("application/json; charset=utf-8", json), resolve = resolver).postings(BoardRef(BoardProvider.GREENHOUSE, "velomoov")).isNotEmpty())
        assertTrue(JobBoardSource(client("text/html", json), resolve = resolver).postings(BoardRef(BoardProvider.GREENHOUSE, "velomoov")).isEmpty())
    }
}
