package lab.doppio.bloom.data.sources.facts

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.core.discovery.Posting
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.Reply
import lab.doppio.bloom.data.sources.failure
import lab.doppio.bloom.data.sources.fixture
import lab.doppio.bloom.data.sources.html
import lab.doppio.bloom.data.sources.json
import lab.doppio.bloom.data.sources.redirect
import java.net.InetAddress
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JobBoardSourceTest {
    private val now = Instant.parse("2026-10-10T20:00:00Z")
    private fun source(http: MockHttp) = JobBoardSource(http.client, MutableClock(now))

    @Test
    fun `postings reads the public API of the board`() = runTest {
        val http = MockHttp { json(fixture("greenhouse.json")) }
        val postings = source(http).postings(BoardRef(BoardProvider.GREENHOUSE, "doctolib"))
        assertEquals(3, postings.size)
        assertEquals(1, http.requests.size)
        assertTrue(http.urls.single().contains("doctolib"))
    }

    @Test
    fun `an unreachable or malformed board gives no postings`() = runTest {
        val ref = BoardRef(BoardProvider.LEVER, "swile")
        assertEquals(emptyList(), source(MockHttp { failure() }).postings(ref))
        assertEquals(emptyList(), source(MockHttp { json("<not json") }).postings(ref))
    }

    @Test
    fun `find follows the links of the company site until a board shows up`() = runTest {
        val http = MockHttp { request ->
            if (request.url.encodedPath == "/careers") html("""<a href="https://jobs.lever.co/swile">Postuler</a>""") else failure()
        }
        assertEquals(BoardRef(BoardProvider.LEVER, "swile"), source(http).find("swile.co"))
        assertEquals(listOf("https://swile.co", "https://swile.co/careers"), http.urls)
        assertNull(source(MockHttp { html("<p>rien</p>") }).find("swile.co"))
    }

    private val publicDns: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.215.14")) }

    /** Reads the site of acme.fr from [pages], everything else answers 404, and gives the board found with the addresses called. */
    private suspend fun lookup(vararg pages: Pair<String, Reply>): Pair<BoardRef?, List<String>> {
        val site = pages.toMap()
        val http = MockHttp { site[it.url.toString()] ?: failure(HttpStatusCode.NotFound) }
        return JobBoardSource(http.client, MutableClock(now), publicDns).find("acme.fr") to http.urls
    }

    private val home = "https://acme.fr"
    private val guesses = listOf("https://acme.fr/careers", "https://acme.fr/jobs", "https://acme.fr/recrutement")
    private val acme = BoardRef(BoardProvider.ASHBY, "acme")

    /** A careers page as Doctolib builds it: no link at all, the offers are data in a script. */
    private val scripted = html("""<main></main><script>var data = {"list":"{\"url\":\"https:\\\/\\\/jobs.ashbyhq.com\\\/acme\\\/b747\"}"};</script>""")

    @Test
    fun `le lien carrières de l'accueil est suivi sur un sous-domaine, et le tableau trouvé dans son script`() = runTest {
        val found = lookup(home to html("""<footer><a href="https://careers.acme.fr/?origin=footer">Carrières</a></footer>"""), "https://careers.acme.fr/?origin=footer" to scripted)
        assertEquals(acme to listOf(home, "https://careers.acme.fr/?origin=footer"), found)
    }

    @Test
    fun `un lien carrières relatif part de l'adresse où l'accueil a mené`() = runTest {
        val found = lookup(home to redirect("https://www.acme.fr/fr/"), "https://www.acme.fr/fr/" to html("""<a href="equipe">On recrute</a>"""), "https://www.acme.fr/fr/equipe" to scripted)
        assertEquals(acme to listOf(home, "https://www.acme.fr/fr/", "https://www.acme.fr/fr/equipe"), found)
    }

    @Test
    fun `un lien carrières vers un autre domaine n'est pas appelé`() = runTest {
        val found = lookup(home to html("""<a href="https://jobs.acme.com/">Carrières</a>"""), "https://jobs.acme.com/" to scripted)
        assertEquals(null to (listOf(home) + guesses), found)
    }

    @Test
    fun `une redirection vers un autre domaine n'est pas suivie, même pour revenir ensuite`() = runTest {
        val page = html("""<a href="/equipe">Nous rejoindre</a>""")
        val called = listOf(home, "https://acme.fr/equipe") + guesses
        assertEquals(null to called, lookup(home to page, "https://acme.fr/equipe" to redirect("https://acme.com/jobs"), "https://acme.com/jobs" to scripted))
        val back = lookup(
            home to page, "https://acme.fr/equipe" to redirect("https://acme.com/jobs"),
            "https://acme.com/jobs" to redirect("https://careers.acme.fr/"), "https://careers.acme.fr/" to scripted,
        )
        assertEquals(null to called, back)
    }

    @Test
    fun `une redirection dans le domaine est suivie`() = runTest {
        val found = lookup(home to html("""<a href="/equipe">Nous rejoindre</a>"""), "https://acme.fr/equipe" to redirect("https://careers.acme.fr/"), "https://careers.acme.fr/" to scripted)
        assertEquals(acme to listOf(home, "https://acme.fr/equipe", "https://careers.acme.fr/"), found)
    }

    @Test
    fun `sans lien carrières, seules les adresses habituelles sont lues`() = runTest {
        assertEquals(null to (listOf(home) + guesses), lookup(home to html("""<a href="/produit">Produit</a>""")))
        assertEquals(null to (listOf(home) + guesses), lookup(), "the home page cannot be read")
    }

    @Test
    fun `une seule page de plus est lue, et pas une adresse déjà prévue`() = runTest {
        val two = lookup(home to html("""<a href="/fr/carrieres">Carrières</a><a href="https://careers.acme.fr/">Careers</a>"""))
        assertEquals(1 + 1 + guesses.size, two.second.size, two.second.toString())
        val planned = lookup(home to html("""<a href="https://www.acme.fr/careers/?from=menu">Careers</a>"""))
        assertEquals(null to (listOf(home) + guesses), planned)
    }

    @Test
    fun `un tableau cité dès l'accueil évite toute autre lecture`() = runTest {
        val found = lookup(home to html("""<a href="/equipe">Carrières</a><a href="https://jobs.ashbyhq.com/acme">Offres</a>"""), "https://acme.fr/equipe" to scripted)
        assertEquals(acme to listOf(home), found)
    }

    @Test
    fun `result turns the mobile postings into facts at the given time`() = runTest {
        val http = MockHttp { json(fixture("greenhouse.json")) }
        val source = source(http)
        val postings = source.postings(BoardRef(BoardProvider.GREENHOUSE, "doctolib"))
        val result = source.result(7, postings, now)
        assertEquals(1, result.facts.size)
        assertTrue(result.facts.single().statement.startsWith("Offre d'emploi « "))
        assertEquals("Offre d'emploi « Staff Mobile Engineer - React Native (x/f/m) » publiée il y a 340 jours", result.facts.single().statement)
        // Without a first-publication date no age is stated
        val undated = postings.map { it.copy(publishedAt = null) }
        assertEquals("Offre d'emploi « Staff Mobile Engineer - React Native (x/f/m) »", source.result(7, undated, now).facts.single().statement)
        assertEquals(now.toString(), result.facts.single().retrievedAt)
        assertTrue(SignalType.HIRING_MOBILE in result.signals.map { it.type })
    }

    @Test
    fun `beyond the cap, the mobile postings in France are kept before the ones abroad`() {
        val source = source(MockHttp { json(fixture("greenhouse.json")) })
        fun posting(title: String, location: String?) = Posting(title, "https://jobs.example/$title", null, location, dateIsFirstPublication = false)
        val postings = listOf(
            posting("iOS Berlin", "Berlin, Berlin, Germany"),
            posting("iOS Unknown", null),
            posting("iOS Paris", "Paris, Paris, France"),
            posting("iOS Montreal", "Montreal, QC, Canada"),
            posting("iOS Lyon", "Lyon (69)"),
        )
        val kept = source.result(7, postings, now, max = 3).facts.map { it.sourceUrl.substringAfterLast('/') }
        assertEquals(listOf("iOS Paris", "iOS Lyon", "iOS Unknown"), kept)
    }
}
