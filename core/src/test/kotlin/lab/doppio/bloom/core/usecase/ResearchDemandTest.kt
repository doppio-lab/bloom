package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.PublicUrls
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandFindingKind
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.AppFound
import lab.doppio.bloom.core.port.DemandResearchPlan
import lab.doppio.bloom.core.port.WebResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ResearchDemandTest {
    private val demand = Demand("codeur:1", "Codeur", "Application de réservation", "https://www.codeur.com/projects/1-appli")
    private val planner = FakeDemandResearchPlanner()
    private val apps = FakeAppSearch()
    private val web = FakeWebSearch()
    private val pages = FakeCitedPages()
    private val request = "$REQUEST_TEXT Notre site : https://www.salles-bretagne.fr/planning."

    @Test
    fun `les apps comparables, les pages citées et les résultats web deviennent des constats avec leur source`() = runTest {
        val findings = ResearchDemand(planner, apps, web, pages)(demand, request)
        assertEquals(
            listOf(
                DemandFinding(DemandFindingKind.APP, "« Resa Sport » (Resa SAS) : 4,6/5 sur 12345 avis", "https://apps.apple.com/fr/app/id1", "Réservez vos cours de sport."),
                DemandFinding(DemandFindingKind.CITED_PAGE, "Notre salle", "https://www.salles-bretagne.fr/planning", "Douze salles en Bretagne."),
                DemandFinding(DemandFindingKind.WEB, "resamania.com", "https://www.resamania.com/api", "API Resamania : Une API REST pour le planning."),
            ),
            findings,
        )
        assertEquals(listOf("réservation cours sport"), apps.terms)
        assertEquals(listOf("Resamania API"), web.queries)
        assertEquals(listOf("https://www.salles-bretagne.fr/planning"), pages.urls)
    }

    @Test
    fun `une app sans note le dit, et la même app trouvée deux fois n'apparaît qu'une fois`() = runTest {
        planner.plan = DemandResearchPlan(listOf("réservation sport", "planning salle"))
        apps.results = listOf(AppFound("Nouvelle App", null, null, null, "https://apps.apple.com/fr/app/id2"))
        val findings = ResearchDemand(planner, apps)(demand, REQUEST_TEXT)
        assertEquals(listOf("« Nouvelle App » : pas encore noté"), findings.map { it.summary })
        assertEquals(2, apps.terms.size)
    }

    @Test
    fun `sans moteur de recherche web, seuls l'App Store et les pages citées sont consultés`() = runTest {
        val findings = ResearchDemand(planner, apps, web = null, pages = pages)(demand, request)
        assertEquals(listOf(DemandFindingKind.APP, DemandFindingKind.CITED_PAGE), findings.map { it.kind })
        assertTrue(web.queries.isEmpty())
    }

    @Test
    fun `sans App Store ni web, le modèle n'est pas consulté`() = runTest {
        ResearchDemand(planner, pages = pages)(demand, request)
        assertEquals(0, planner.calls)
    }

    @Test
    fun `les recherches du modèle sont nettoyées et bornées`() = runTest {
        planner.plan = DemandResearchPlan(
            appStoreQueries = listOf("  réservation\ncours   sport ", "x".repeat(200), "troisième recherche"),
            webQueries = listOf(
                "jean.dupont@salle.fr avis", "appeler le 06 12 34 56 78", "https://interne.example/admin", "ab",
                // A site without its protocol, digits in groups (a company number), and a phone number that the cut would have hidden
                "dupont-btp.fr avis", "SIRET 123 456 789", "x".repeat(50) + " 06 12 34 56 78",
                "Resamania API", "Resamania API", "planning salle de sport logiciel", "une de trop",
            ),
        )
        ResearchDemand(planner, apps, web, pages)(demand, REQUEST_TEXT)
        assertEquals(listOf("réservation cours sport", "x".repeat(60)), apps.terms)
        assertEquals(listOf("Resamania API", "planning salle de sport logiciel"), web.queries)
    }

    @Test
    fun `un résumé gardé est borné, et une même adresse n'apparaît qu'une fois`() = runTest {
        apps.results = listOf(AppFound("N".repeat(500), "S".repeat(500), 4.0, 10, "https://apps.apple.com/fr/app/id9"))
        pages.page = lab.doppio.bloom.core.port.CitedPage("T".repeat(5_000), "Texte")
        web.results = listOf(WebResult("Même page", "https://www.salles-bretagne.fr/planning", "x"), WebResult("Autre", "https://autre.exemple.fr/", "y"))
        val findings = ResearchDemand(planner, apps, web, pages)(demand, request)
        assertTrue(findings.all { it.summary.length <= 200 }, findings.map { it.summary.length }.toString())
        assertEquals(listOf(DemandFindingKind.APP, DemandFindingKind.CITED_PAGE, DemandFindingKind.WEB), findings.map { it.kind })
        assertEquals("autre.exemple.fr", findings.last().summary)
    }

    @Test
    fun `une source en panne n'empêche pas les autres`() = runTest {
        apps.failure = IllegalStateException("HTTP 503")
        pages.page = null
        val findings = ResearchDemand(planner, apps, web, pages)(demand, request)
        assertEquals(listOf(DemandFindingKind.WEB), findings.map { it.kind })

        planner.failure = IllegalStateException("modèle indisponible")
        pages.page = lab.doppio.bloom.core.port.CitedPage("", "Texte")
        val withoutPlan = ResearchDemand(planner, apps, web, pages)(demand, request)
        // No plan, no search: the cited page is still read, named by its site when it has no title
        assertEquals(listOf(DemandFinding(DemandFindingKind.CITED_PAGE, "salles-bretagne.fr", "https://www.salles-bretagne.fr/planning", "Texte")), withoutPlan)
    }

    @Test
    fun `un budget de tokens épuisé remonte`() = runTest {
        planner.failure = AgentBudgetExceeded("Budget du jour atteint")
        assertFailsWith<AgentBudgetExceeded> { ResearchDemand(planner, apps, web, pages)(demand, REQUEST_TEXT) }
        assertTrue(apps.terms.isEmpty())
    }

    @Test
    fun `seule une adresse https publique citée par la demande est lue, deux au plus, jamais la plateforme`() = runTest {
        val text = "Voir http://exemple.fr/a, https://localhost/admin, https://192.168.1.10/x, https://intranet.local/y, https://user:pw@exemple.fr/z, " +
            "https://exemple.fr:8443/p, https://www.codeur.com/projects/2-autre, https://un.exemple.fr/a. https://deux.exemple.fr/b) https://trois.exemple.fr/c"
        ResearchDemand(planner, pages = pages)(demand, text)
        assertEquals(listOf("https://un.exemple.fr/a", "https://deux.exemple.fr/b"), pages.urls)
    }

    @Test
    fun `un résultat web dont l'adresse n'est pas une page https publique est écarté`() = runTest {
        web.results = listOf(WebResult("Interne", "http://10.0.0.1/admin", "x"), WebResult("Public", "https://exemple.fr/page", "y"))
        val findings = ResearchDemand(planner, web = web)(demand, REQUEST_TEXT)
        assertEquals(listOf("exemple.fr"), findings.map { it.summary })
    }

    @Test
    fun `les adresses publiques sont reconnues`() {
        assertTrue(PublicUrls.isPublicHttps("https://www.exemple.fr/page?x=1"))
        listOf("http://exemple.fr", "https://exemple", "https://127.0.0.1/x", "https://[::1]/x", "https://exemple.fr:444/x", "https://a@exemple.fr/x", "https://serveur.internal/x", "ftp://exemple.fr")
            .forEach { assertTrue(!PublicUrls.isPublicHttps(it), it) }
        assertEquals("exemple.fr", PublicUrls.host("https://www.Exemple.fr/page?x=1"))
    }
}
