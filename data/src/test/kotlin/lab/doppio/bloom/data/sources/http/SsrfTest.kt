package lab.doppio.bloom.data.sources.http

import java.net.InetAddress
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.data.sources.facts.JobBoardSource
import lab.doppio.bloom.core.usecase.FakePageReadRepository
import lab.doppio.bloom.data.sources.facts.WebPageSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Names of the tests are public, addresses stay what they are: the network is never asked. */
private val resolver: (String) -> List<InetAddress> = { host ->
    listOf(if (host.first().isDigit() || host == "localhost") InetAddress.getByName(host) else InetAddress.getByName(if (host.endsWith(".internal")) "169.254.169.254" else "93.184.216.34"))
}

class SsrfTest {
    private val html = headersOf(HttpHeaders.ContentType, "text/html")

    @Test
    fun `une page sur un hôte interne n'est jamais demandée`() = runTest {
        val engine = MockEngine { respond("<title>secret</title>", headers = html) }
        val web = WebPageSource(HttpClient(engine), FakePageReadRepository(), resolve = resolver)
        assertNull(web.read(1, "http://localhost:8080/admin"))
        assertNull(web.read(1, "http://169.254.169.254/latest/meta-data/"))
        assertNull(web.read(1, "https://metadata.google.internal/computeMetadata/v1/"))
        assertNull(web.read(1, "file:///etc/passwd"))
        assertNull(JobBoardSource(HttpClient(engine), resolve = resolver).find("10.0.0.5"))
        assertEquals(0, engine.requestHistory.size, "nothing was fetched")
    }

    @Test
    fun `une redirection vers un hôte interne est abandonnée`() = runTest {
        val engine = MockEngine { req ->
            if (req.url.host == "velomoov.fr") respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:5432/"))
            else respond("<title>secret</title>", headers = html)
        }
        assertNull(WebPageSource(HttpClient(engine), FakePageReadRepository(), resolve = resolver).read(1, "https://velomoov.fr"))
        assertEquals(listOf("velomoov.fr"), engine.requestHistory.map { it.url.host })
    }

    @Test
    fun `les redirections vers un hôte public sont suivies`() = runTest {
        val engine = MockEngine { req ->
            when {
                req.url.host == "velomoov.fr" && req.url.encodedPath == "/" -> respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "https://www.velomoov.fr/"))
                req.url.host == "www.velomoov.fr" && req.url.encodedPath == "/" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/accueil"))
                req.url.encodedPath == "/accueil" -> respond("<title>Velomoov</title>", headers = html)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val web = WebPageSource(HttpClient(engine), FakePageReadRepository(), resolve = resolver)
        assertEquals("Page lue : Velomoov", web.read(1, "https://velomoov.fr/")?.fact?.statement, "two hops, one of them a relative Location")
    }
}
