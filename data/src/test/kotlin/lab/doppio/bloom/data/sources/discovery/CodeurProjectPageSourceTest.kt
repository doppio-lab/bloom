package lab.doppio.bloom.data.sources.discovery

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.failure
import lab.doppio.bloom.data.sources.html
import lab.doppio.bloom.data.sources.redirect
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The public page of a Codeur project, against a saved page (data/src/test/resources/codeur). No test reaches the network. */
@OptIn(ExperimentalCoroutinesApi::class)
class CodeurProjectPageSourceTest {
    private val url = "https://www.codeur.com/projects/900001-application-mobile-de-reservation"
    private val demand = Demand("codeur:900001", "Codeur", "Application mobile de réservation pour un réseau de salles de sp", url)
    private val clock = MutableClock(Instant.parse("2026-11-04T09:00:00Z"))

    private fun page(name: String) = checkNotNull(javaClass.getResource("/codeur/$name")).readText()
    private fun source(http: MockHttp) = CodeurProjectPageSource(http.client, clock)

    @Test
    fun `la page d'un projet ouvert donne le titre, la description, le statut et le nombre d'offres`() = runTest {
        val http = MockHttp { html(page("project-open.html")) }
        val read = assertIs<DemandPageResult.Read>(source(http).read(demand)).page

        assertEquals("Application mobile de réservation pour un réseau de salles de sport", read.title)
        assertEquals(
            "Nous gérons un réseau de 12 salles de sport et nous cherchons un prestataire pour créer une application iOS et Android.\n\n" +
                "Les adhérents doivent pouvoir réserver un cours, recevoir un rappel et annuler jusqu'à deux heures avant. " +
                "Le planning existe déjà dans notre logiciel de gestion.\n\n" +
                "Merci d'indiquer une réalisation comparable.",
            read.description,
        )
        assertEquals(DemandPageStatus.OPEN, read.status)
        assertEquals(38, read.offers)
    }

    @Test
    fun `les statuts En travail et Fermé sont reconnus`() = runTest {
        val closed = assertIs<DemandPageResult.Read>(source(MockHttp { html(page("project-closed.html")) }).read(demand)).page
        assertEquals(DemandPageStatus.CLOSED, closed.status)
        val working = page("project-open.html").replace("</svg> Ouvert", "</svg> En travail")
        assertEquals(DemandPageStatus.IN_PROGRESS, assertIs<DemandPageResult.Read>(source(MockHttp { html(working) }).read(demand)).page.status)
    }

    @Test
    fun `une redirection 301 signale un projet retiré, sans suivre la redirection`() = runTest {
        val http = MockHttp { redirect("https://www.codeur.com/creation-application-mobile") }
        assertEquals(DemandPageResult.Gone, source(http).read(demand))
        assertEquals(listOf(url), http.urls)
        assertEquals(DemandPageResult.Gone, source(MockHttp { failure(HttpStatusCode.NotFound) }).read(demand))
    }

    @Test
    fun `seule une redirection définitive vers une autre page du site signale un projet retiré`() = runTest {
        val unexpected = DemandPageResult.Unreadable("redirection inattendue")
        // A sign-in wall, a maintenance page or another host say nothing about the project
        assertEquals(unexpected, source(MockHttp { redirect("https://www.codeur.com/users/sign_in", HttpStatusCode.Found) }).read(demand))
        assertEquals(unexpected, source(MockHttp { redirect("/maintenance", HttpStatusCode.TemporaryRedirect) }).read(demand))
        assertEquals(unexpected, source(MockHttp { redirect("https://challenge.example/check") }).read(demand))
        assertEquals(DemandPageResult.Gone, source(MockHttp { redirect("/creation-application-mobile", HttpStatusCode.PermanentRedirect) }).read(demand))
    }

    @Test
    fun `une description avec une liste, un intertitre ou du texte hors paragraphe est gardée en entier`() = runTest {
        val rich = page("project-open.html").replace(
            "<p>Merci d'indiquer une réalisation comparable.</p>",
            "Ligne sans paragraphe.<h3>Fonctions attendues</h3><ul><li>Réserver un cours</li><li>Annuler <b>sans frais</b></li></ul><div>Budget à discuter.</div>",
        )
        val read = assertIs<DemandPageResult.Read>(source(MockHttp { html(rich) }).read(demand)).page
        assertEquals(
            "Ligne sans paragraphe.\n\n" +
                "Nous gérons un réseau de 12 salles de sport et nous cherchons un prestataire pour créer une application iOS et Android.\n\n" +
                "Les adhérents doivent pouvoir réserver un cours, recevoir un rappel et annuler jusqu'à deux heures avant. " +
                "Le planning existe déjà dans notre logiciel de gestion.\n\n" +
                "Fonctions attendues\n\n- Réserver un cours\n\n- Annuler sans frais\n\nBudget à discuter.",
            read.description,
        )
    }

    @Test
    fun `un projet qui a changé d'adresse n'est ni retiré ni suivi`() = runTest {
        val http = MockHttp { redirect("https://www.codeur.com/projects/900001-nouveau-titre") }
        assertEquals(DemandPageResult.Unreadable("le projet a changé d'adresse"), source(http).read(demand))
        assertEquals(listOf(url), http.urls)
    }

    @Test
    fun `une erreur HTTP ou de transport rend la page illisible, sans nouvel essai`() = runTest {
        val blocked = MockHttp { failure(HttpStatusCode.Forbidden) }
        assertEquals(DemandPageResult.Unreadable("HTTP 403"), source(blocked).read(demand))
        assertEquals(1, blocked.requests.size)
        val down = MockHttp { error("connection reset") }
        assertEquals(DemandPageResult.Unreadable("connection reset"), source(down).read(demand))
        assertEquals(1, down.requests.size)
    }

    @Test
    fun `une page dont la mise en page a changé est illisible plutôt que devinée`() = runTest {
        val unexpected = DemandPageResult.Unreadable("mise en page inattendue")
        val open = page("project-open.html")
        assertEquals(unexpected, source(MockHttp { html("<html><body><h1>Vérification en cours</h1></body></html>") }).read(demand))
        assertEquals(unexpected, source(MockHttp { html(open.replace("project-description", "description")) }).read(demand))
        assertEquals(unexpected, source(MockHttp { html(open.replace("Budget indicatif\"", "Budget\"")) }).read(demand))
        assertEquals(unexpected, source(MockHttp { html(open.replace("</svg> Ouvert", "</svg> Suspendu")) }).read(demand))
    }

    @Test
    fun `une adresse hors de codeur com ou avec des paramètres n'atteint jamais le réseau`() = runTest {
        val http = MockHttp { html(page("project-open.html")) }
        val unexpected = DemandPageResult.Unreadable("adresse de projet inattendue")
        listOf(
            "https://example.com/projects/900001-application",
            "http://www.codeur.com/projects/900001-application",
            "https://www.codeur.com/projects/900001-application?page=2",
            "https://www.codeur.com/projects",
            "https://www.codeur.com/users/900001-application",
        ).forEach { assertEquals(unexpected, source(http).read(demand.copy(url = it)), it) }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `la requête n'ajoute aucun paramètre à l'adresse du projet`() = runTest {
        val http = MockHttp { html(page("project-open.html")) }
        source(http).read(demand)
        assertEquals(listOf(url), http.urls)
        assertTrue(http.requests.single().url.parameters.isEmpty())
    }

    @Test
    fun `deux lectures sont espacées par le limiteur`() = runTest {
        val source = source(MockHttp { html(page("project-open.html")) })
        source.read(demand)
        assertEquals(0, currentTime)
        source.read(demand)
        assertEquals(10_000, currentTime)
    }
}
