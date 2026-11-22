package lab.doppio.bloom.data.sources.discovery

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.port.CitedPage
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.failure
import lab.doppio.bloom.data.sources.html
import lab.doppio.bloom.data.sources.json
import lab.doppio.bloom.data.sources.redirect
import java.net.InetAddress
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A page cited by a stranger's request: read only when everything about its address is public. No test reaches the network or the DNS. */
class CitedPageSourceTest {
    private val clock = MutableClock(Instant.parse("2026-11-22T10:00:00Z"))
    private val url = "https://www.salles-bretagne.fr/planning"
    private val page = "<html><head><title> Nos salles </title><script>var x = 1</script></head><body><nav>Menu</nav><p>Douze salles en Bretagne.</p><footer>Mentions</footer></body></html>"

    private fun source(http: MockHttp, vararg addresses: String = arrayOf("203.0.113.10")) =
        CitedPageSource(http.client, clock) { addresses.map { InetAddress.getByName(it) } }

    @Test
    fun `une page publique donne son titre et son texte visible, borné`() = runTest {
        val http = MockHttp { html(page) }
        assertEquals(CitedPage("Nos salles", "Douze salles en Bretagne."), source(http).read(url, 500))
        assertEquals(listOf(url), http.urls)
        assertEquals("Douze", source(MockHttp { html(page) }).read(url, 5)!!.text)
    }

    @Test
    fun `une page énorme n'est lue que jusqu'à la limite`() = runTest {
        val huge = "<html><head><title>Grande page</title></head><body><p>Début utile.</p>" + "<p>remplissage</p>".repeat(120_000) + "<p>FIN</p></body></html>"
        assertTrue(huge.length > 2 * CitedPageSource.MAX_PAGE_BYTES)
        val read = source(MockHttp { html(huge) }).read(url, Int.MAX_VALUE)!!
        assertEquals("Grande page", read.title)
        assertTrue(read.text.startsWith("Début utile."))
        assertTrue("FIN" !in read.text)
        assertTrue(read.text.length < CitedPageSource.MAX_PAGE_BYTES)
    }

    @Test
    fun `un nom qui mène à une adresse interne n'est jamais lu`() = runTest {
        val http = MockHttp { html(page) }
        listOf(
            "127.0.0.1", "10.0.0.5", "192.168.1.10", "172.16.3.4", "169.254.169.254", "100.64.1.1", "0.0.0.0", "::1", "fd12:3456::1", "fe80::1",
            // Reserved or translated ranges that can lead inside: "this network", protocol assignments, benchmarking, reserved, NAT64, 6to4
            "0.1.2.3", "192.0.0.8", "198.18.0.1", "240.0.0.1", "255.255.255.255", "64:ff9b::7f00:1", "2002:7f00:1::1",
        ).forEach { address ->
            assertNull(source(http, address).read(url, 500), address)
        }
        // One internal address among public ones is enough to refuse
        assertNull(source(http, "203.0.113.10", "10.0.0.5").read(url, 500))
        assertNull(CitedPageSource(http.client, clock) { emptyList() }.read(url, 500))
        assertNull(CitedPageSource(http.client, clock) { error("unknown host") }.read(url, 500))
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `une adresse qui n'est pas une page https publique n'atteint ni le DNS ni le réseau`() = runTest {
        val http = MockHttp { html(page) }
        var resolved = 0
        val source = CitedPageSource(http.client, clock) { resolved++; listOf(InetAddress.getByName("203.0.113.10")) }
        listOf("http://www.salles-bretagne.fr/planning", "https://localhost/admin", "https://192.168.1.10/x", "https://exemple.fr:8443/x", "https://a:b@exemple.fr/x", "ftp://exemple.fr/x")
            .forEach { assertNull(source.read(it, 500), it) }
        assertEquals(0, resolved)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `une redirection n'est pas suivie, une erreur ou un contenu qui n'est pas du HTML ne donnent rien`() = runTest {
        val redirected = MockHttp { redirect("https://localhost/admin") }
        assertNull(source(redirected).read(url, 500))
        assertEquals(listOf(url), redirected.urls)
        assertNull(source(MockHttp { failure(HttpStatusCode.Forbidden) }).read(url, 500))
        assertNull(source(MockHttp { json("""{"secret":"x"}""") }).read(url, 500))
        assertNull(source(MockHttp { error("connection reset") }).read(url, 500))
    }
}
