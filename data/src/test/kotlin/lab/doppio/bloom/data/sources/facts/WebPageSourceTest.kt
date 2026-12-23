package lab.doppio.bloom.data.sources.facts

import lab.doppio.bloom.data.sources.Reply
import java.net.InetAddress
import io.ktor.http.HttpStatusCode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.port.WebLink
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.failure
import lab.doppio.bloom.data.sources.html
import lab.doppio.bloom.data.sources.xml
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebPageSourceTest {
    private val now = Instant.parse("2026-11-06T10:00:00Z")
    private val page = """<html><head><title>Carrières Acme</title><script>var secret = 1;</script><style>p { color: red }</style></head>
        <body><nav>Menu principal</nav><h1>Rejoignez-nous</h1><p>Nous recrutons un développeur Kotlin.</p>
        <footer>Mentions légales</footer><noscript>Activez JavaScript</noscript></body></html>"""

    private val publicDns: (String) -> List<InetAddress> = { host ->
        // A literal address resolves to itself, a name to a public address, except the one that points inside
        listOf(InetAddress.getByName(if (host.first().isDigit()) host else if (host == "interne.acme.fr") "10.0.0.5" else "93.184.215.14"))
    }

    private fun source(http: MockHttp) = WebPageSource(http.client, MutableClock(now), publicDns)

    @Test
    fun `read returns the visible text and a fact that cites the exact URL`() = runTest {
        val http = MockHttp { html(page) }
        val (fact, text) = assertNotNull(source(http).read(7, "https://acme.fr/carrieres", 4_000))
        assertEquals(listOf("https://acme.fr/carrieres"), http.urls)
        assertEquals("Rejoignez-nous Nous recrutons un développeur Kotlin.", text)
        assertEquals("Page lue : Carrières Acme", fact.statement)
        assertEquals(FactKind.WEB_PAGE, fact.kind)
        assertEquals("https://acme.fr/carrieres", fact.sourceUrl)
        assertEquals(now.toString(), fact.retrievedAt)
        assertEquals(text, fact.excerpt)
        for (hidden in listOf("secret", "Menu principal", "Mentions légales", "Activez", "color")) assertFalse(hidden in text)
    }

    @Test
    fun `read truncates the text to maxChars and the excerpt to 500`() = runTest {
        val long = "<html><body><p>${"a".repeat(2_000)}</p></body></html>"
        val (fact, text) = assertNotNull(source(MockHttp { html(long) }).read(7, "https://acme.fr", 1_200))
        assertEquals(1_200, text.length)
        assertEquals(500, fact.excerpt!!.length)
        assertEquals(10, source(MockHttp { html(long) }).read(7, "https://acme.fr", 10)!!.text.length)
    }

    @Test
    fun `a page without a title is named after its URL`() = runTest {
        val (fact, _) = source(MockHttp { html("<html><body>Bonjour</body></html>") }).read(7, "https://acme.fr", 100)!!
        assertEquals("Page lue : https://acme.fr", fact.statement)
    }

    @Test
    fun `a transport error gives null`() = runTest {
        val client = HttpClient(MockEngine { throw IOException("connexion refusée") })
        assertNull(WebPageSource(client, MutableClock(now), publicDns).read(7, "https://acme.fr", 100))
    }

    @Test
    fun `an HTTP error page gives null, its body is never read as the company's page`() = runTest {
        assertNull(source(MockHttp { failure() }).read(7, "https://acme.fr", 100))
    }

    private fun redirect(to: String) = Reply("", HttpStatusCode.Found, headers = mapOf("Location" to to))

    @Test
    fun `une redirection vers le site public est suivie, adresse relative comprise`() = runTest {
        val http = MockHttp { request ->
            when (request.url.toString()) {
                "http://acme.fr" -> redirect("https://www.acme.fr/")
                "https://www.acme.fr/" -> redirect("/fr")
                else -> html(page)
            }
        }
        val read = assertNotNull(source(http).read(7, "http://acme.fr", 100))
        assertEquals("https://www.acme.fr/fr", http.urls.last())
        assertEquals("https://www.acme.fr/fr", read.fact.sourceUrl, "the fact cites the page the text came from")
    }

    @Test
    fun `les liens de la page sont rendus en adresses absolues, menu et pied de page compris`() = runTest {
        val body = """<html><body><nav><a href="/carrieres"> Nous   rejoindre </a><a href="#haut">Haut</a></nav>
            <a href="produit#prix">Produit</a><a href="/carrieres#offres">Offres</a><a href="mailto:rh@acme.fr">Écrire</a>
            <a href="https://jobs.lever.co/acme" aria-label="Offres Lever"><svg></svg></a><footer><a href="/blog">Blog</a></footer></body></html>"""
        val links = assertNotNull(source(MockHttp { html(body) }).read(7, "https://acme.fr/", 100)).links
        assertEquals(
            listOf(
                WebLink("Nous rejoindre", "https://acme.fr/carrieres"), WebLink("Produit", "https://acme.fr/produit"),
                WebLink("Offres Lever", "https://jobs.lever.co/acme"), WebLink("Blog", "https://acme.fr/blog"),
            ),
            links,
        )
    }

    @Test
    fun `les liens relatifs partent de l'adresse finale`() = runTest {
        val http = MockHttp { if (it.url.toString() == "https://acme.fr/") redirect("https://www.acme.fr/fr/") else html("""<a href="jobs">Jobs</a>""") }
        assertEquals(listOf("https://www.acme.fr/fr/jobs"), source(http).read(7, "https://acme.fr/", 100)!!.links.map { it.url })
    }

    @Test
    fun `le sitemap donne ses adresses`() = runTest {
        val http = MockHttp { xml("<urlset><url><loc> https://acme.fr/jobs </loc></url><url><loc>https://acme.fr/a?b=1&amp;c=2</loc></url></urlset>") }
        assertEquals(listOf("https://acme.fr/jobs", "https://acme.fr/a?b=1&c=2"), source(http).sitemap("acme.fr"))
        assertEquals(listOf("https://acme.fr/sitemap.xml"), http.urls)
    }

    @Test
    fun `un index de sitemaps est suivi sur trois fichiers au plus, sans s'enfoncer`() = runTest {
        val index = "<sitemapindex>" + (1..5).joinToString("") { "<sitemap><loc>https://acme.fr/s$it.xml</loc></sitemap>" } + "</sitemapindex>"
        val http = MockHttp { request ->
            when (val path = request.url.encodedPath) {
                "/sitemap.xml", "/s2.xml" -> xml(index)
                else -> xml("<urlset><url><loc>https://acme.fr$path/page</loc></url></urlset>")
            }
        }
        assertEquals(listOf("https://acme.fr/s1.xml/page", "https://acme.fr/s3.xml/page"), source(http).sitemap("acme.fr"))
        assertEquals(4, http.urls.size)
    }

    @Test
    fun `un sitemap absent, en HTML ou sur une adresse interne donne une liste vide`() = runTest {
        assertEquals(emptyList(), source(MockHttp { failure(HttpStatusCode.NotFound) }).sitemap("acme.fr"))
        assertEquals(emptyList(), source(MockHttp { html("<url><loc>https://acme.fr/jobs</loc></url>") }).sitemap("acme.fr"))
        val inside = MockHttp { xml("<urlset></urlset>") }
        assertEquals(emptyList(), source(inside).sitemap("interne.acme.fr"))
        assertTrue(inside.urls.isEmpty())
    }

    @Test
    fun `une adresse interne n'est jamais appelée, directement ou par redirection`() = runTest {
        for (target in listOf("http://169.254.169.254/latest/meta-data", "http://127.0.0.1/", "https://interne.acme.fr/", "https://acme.fr:5432/", "file:///etc/passwd")) {
            val direct = MockHttp { html(page) }
            assertNull(source(direct).read(7, target, 100), target)
            assertTrue(direct.urls.isEmpty(), target)
            val redirected = MockHttp { redirect(target) }
            assertNull(source(redirected).read(7, "https://acme.fr", 100), target)
            assertEquals(1, redirected.urls.size, target)
        }
    }

    @Test
    fun `une boucle de redirections s'arrête`() = runTest {
        val http = MockHttp { redirect("https://acme.fr/encore") }
        assertNull(source(http).read(7, "https://acme.fr", 100))
        assertEquals(6, http.urls.size)
    }
}
