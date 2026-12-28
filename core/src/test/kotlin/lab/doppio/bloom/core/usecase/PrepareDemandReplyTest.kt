package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.model.DemandReplyBasis
import lab.doppio.bloom.core.model.DemandReplyDraft
import lab.doppio.bloom.core.model.DemandReplyLimits
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.model.DemandReplyState
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrepareDemandReplyTest {
    private val demands = FakeDemandReplyRepository().apply { add() }
    private val writer = FakeDemandReplyWriter()
    private val pages = FakeDemandPages()
    private val clock = clockAt(WEDNESDAY_MORNING)
    private val pasteOnly = PrepareDemandReply(demands, writer, clock)
    private val withPages = PrepareDemandReply(demands, writer, clock, pages)

    private suspend fun PrepareDemandReply.run(text: String? = null, key: String = "codeur:1"): DemandReplyState =
        assertIs<PrepareDemandReply.Request.Accepted>(request(key, text)).run()

    // --- Pasted text ----------------------------------------------------------------------------------

    @Test
    fun `le texte collé donne une réponse enregistrée`() = runTest {
        assertEquals(DemandReplyState.READY, pasteOnly.run(REQUEST_TEXT))
        val reply = demands.row().reply!!
        assertEquals("Bonjour, une question ?", reply.body)
        assertEquals(DemandReplyBasis.PASTED, reply.basis)
        assertEquals("2026-11-04T09:00:00Z", reply.createdAt)
        assertEquals(REQUEST_TEXT, writer.calls.single().second)
    }

    @Test
    fun `sans texte collé ni lecteur de page, la demande est refusée avec la phrase attendue`() = runTest {
        val e = assertFailsWith<IllegalArgumentException> { pasteOnly.request("codeur:1") }
        assertEquals("Collez le texte de la demande pour préparer la réponse", e.message)
        assertEquals("Collez le texte de la demande pour préparer la réponse", assertFailsWith<IllegalArgumentException> { pasteOnly.request("codeur:1", "   ") }.message)
    }

    @Test
    fun `un texte trop court est refusé avant tout appel au rédacteur`() = runTest {
        val e = assertFailsWith<IllegalArgumentException> { pasteOnly.request("codeur:1", "J'en ai pas.") }
        assertEquals("Le texte collé est trop court pour préparer une réponse", e.message)
        assertTrue(writer.calls.isEmpty())
    }

    @Test
    fun `le texte collé est tronqué à la limite avant d'être confié au rédacteur`() = runTest {
        pasteOnly.run("a".repeat(DemandReplyLimits.MAX_REQUEST_CHARS + 500))
        assertEquals(DemandReplyLimits.MAX_REQUEST_CHARS, writer.calls.single().second.length)
    }

    @Test
    fun `une demande inconnue ou écartée n'est pas trouvée`() = runTest {
        assertEquals(PrepareDemandReply.Request.NotFound, pasteOnly.request("codeur:404", REQUEST_TEXT))
        demands.dismissed += "codeur:1"
        assertEquals(PrepareDemandReply.Request.NotFound, pasteOnly.request("codeur:1", REQUEST_TEXT))
    }

    @Test
    fun `une demande déjà en préparation n'est pas lancée deux fois`() = runTest {
        val first = assertIs<PrepareDemandReply.Request.Accepted>(pasteOnly.request("codeur:1", REQUEST_TEXT))
        assertTrue(pasteOnly.isRunning("codeur:1"))
        assertEquals(PrepareDemandReply.Request.AlreadyRunning, pasteOnly.request("codeur:1", REQUEST_TEXT))
        first.run()
        assertTrue(!pasteOnly.isRunning("codeur:1"))
        assertIs<PrepareDemandReply.Request.Accepted>(pasteOnly.request("codeur:1", REQUEST_TEXT))
    }

    @Test
    fun `refaire remplace la réponse précédente`() = runTest {
        pasteOnly.run(REQUEST_TEXT)
        writer.draft = writer.draft.copy(body = "Bonjour, autre version ?")
        pasteOnly.run(REQUEST_TEXT)
        assertEquals("Bonjour, autre version ?", demands.row().reply!!.body)
    }

    @Test
    fun `une réponse vide est un échec, jamais une réponse prête`() = runTest {
        val good = writer.draft
        writer.draft = good.copy(body = " \n", guardReport = listOf("[BLOCK] message-vide : le message est vide"))
        assertEquals(DemandReplyState.FAILED, pasteOnly.run(REQUEST_TEXT))
        assertNull(demands.row().reply)
        assertEquals(DemandReplyOutcome.WRITER_FAILED, demands.row().attempt.outcome)
        assertEquals(1, demands.row().attempt.attempts)
        val view = ListDemands(demands, pasteOnly)().single()
        assertEquals(DemandReplyState.FAILED to "Le modèle a rendu une réponse vide", view.state to view.error)

        // A reply written before is not replaced by nothing
        writer.draft = good
        pasteOnly.run(REQUEST_TEXT)
        writer.draft = good.copy(body = "")
        assertEquals(DemandReplyState.FAILED, pasteOnly.run(REQUEST_TEXT))
        assertEquals("Bonjour, une question ?", demands.row().reply?.body)
    }

    @Test
    fun `un échec du rédacteur est noté sur la demande et la réponse précédente est gardée`() = runTest {
        pasteOnly.run(REQUEST_TEXT)
        writer.failure = IllegalStateException("modèle indisponible")
        assertEquals(DemandReplyState.FAILED, pasteOnly.run(REQUEST_TEXT))
        val row = demands.row()
        assertEquals("Bonjour, une question ?", row.reply!!.body)
        assertEquals(DemandReplyOutcome.WRITER_FAILED, row.attempt.outcome)
        assertEquals("modèle indisponible", row.attempt.error)
        assertEquals(1, row.attempt.attempts)
    }

    @Test
    fun `un budget de tokens épuisé est noté sans compter d'essai`() = runTest {
        writer.failure = AgentBudgetExceeded("Budget du jour atteint")
        assertEquals(DemandReplyState.FAILED, pasteOnly.run(REQUEST_TEXT))
        assertEquals(DemandReplyOutcome.BUDGET, demands.row().attempt.outcome)
        assertEquals(0, demands.row().attempt.attempts)
    }

    @Test
    fun `les pièges détectés par le code s'ajoutent à la mise en garde du rédacteur`() = runTest {
        writer.draft = DemandReplyDraft("u", "a", "Bonjour ?", caution = "Budget indiqué très bas", referenceKey = "playguide", guardReport = listOf("[WARN] x : y"))
        pasteOnly.run("$REQUEST_TEXT Le développement doit être fait en Flutter, par un freelance uniquement.")
        val reply = demands.row().reply!!
        assertEquals(
            listOf("La demande cite Flutter, que Doppio ne pratique pas", "La demande dit chercher un freelance, Doppio est un studio", "Budget indiqué très bas"),
            reply.cautions,
        )
        assertEquals("playguide", reply.referenceKey)
        assertEquals(listOf("[WARN] x : y"), reply.guardReport)
    }

    // --- Research before writing ------------------------------------------------------------------------

    @Test
    fun `les constats de la recherche sont confiés au rédacteur et gardés avec la réponse, sans leur contenu`() = runTest {
        val prepare = PrepareDemandReply(demands, writer, clock, research = ResearchDemand(FakeDemandResearchPlanner(), FakeAppSearch(), FakeWebSearch(), FakeCitedPages()))
        prepare.run(REQUEST_TEXT)
        val given = writer.findings.single()
        assertEquals(listOf("« Resa Sport » (Resa SAS) : 4,6/5 sur 12345 avis", "resamania.com"), given.map { it.summary })
        assertEquals("Réservez vos cours de sport.", given.first().excerpt)
        val kept = demands.row().reply!!.research
        assertEquals(given.map { it.summary to it.url }, kept.map { it.summary to it.url })
        assertTrue(kept.all { it.excerpt.isEmpty() })
    }

    @Test
    fun `une réponse qui cite une application trouvée le signale, pour vérifier ce qui en est dit`() = runTest {
        val apps = FakeAppSearch().apply {
            results = listOf(
                lab.doppio.bloom.core.port.AppFound("EVERSPORTS Réserver sport", "Eversport GmbH", 4.2, 61, "https://apps.apple.com/fr/app/id1"),
                lab.doppio.bloom.core.port.AppFound("Padel Now: Calendrier, Tournoi", "PADEL NOW", 4.8, 403, "https://apps.apple.com/fr/app/id2"),
            )
        }
        val prepare = PrepareDemandReply(demands, writer, clock, research = ResearchDemand(FakeDemandResearchPlanner(), apps))
        writer.draft = writer.draft.copy(body = "Bonjour, les solutions comme Eversport existent déjà. Une question ?", caution = "Budget bas")
        prepare.run(REQUEST_TEXT)
        assertEquals(
            listOf("Budget bas", "La réponse cite l'application « EVERSPORTS Réserver sport » : vérifier ce qui en est dit"),
            demands.row().reply!!.cautions,
        )
        // No app named, no caution
        writer.draft = writer.draft.copy(body = "Bonjour, une question ?", caution = null)
        prepare.run(REQUEST_TEXT)
        assertEquals(emptyList(), demands.row().reply!!.cautions)
    }

    @Test
    fun `une recherche en panne n'empêche pas la rédaction, un budget épuisé pendant la recherche si`() = runTest {
        val planner = FakeDemandResearchPlanner(failure = IllegalStateException("modèle indisponible"))
        val prepare = PrepareDemandReply(demands, writer, clock, research = ResearchDemand(planner, FakeAppSearch()))
        assertEquals(DemandReplyState.READY, prepare.run(REQUEST_TEXT))
        assertEquals(emptyList(), demands.row().reply!!.research)

        planner.failure = AgentBudgetExceeded("Budget du jour atteint")
        assertEquals(DemandReplyState.FAILED, prepare.run(REQUEST_TEXT))
        assertEquals(DemandReplyOutcome.BUDGET, demands.row().attempt.outcome)
        assertEquals(1, writer.calls.size)
    }

    // --- Page of the project ----------------------------------------------------------------------------

    @Test
    fun `la page lue donne le texte et la date de lecture est notée`() = runTest {
        assertEquals(DemandReplyState.READY, withPages.run())
        assertEquals(REQUEST_TEXT, writer.calls.single().second)
        assertEquals(DemandReplyBasis.PAGE, demands.row().reply!!.basis)
        assertEquals(WEDNESDAY_MORNING, demands.row().pageReadAt)
    }

    @Test
    fun `une demande fermée ou en travail est marquée fermée sans appeler le rédacteur`() = runTest {
        pages.result = openPage(status = DemandPageStatus.CLOSED)
        assertEquals(DemandReplyState.CLOSED, withPages.run())
        assertEquals(DemandClosure.CLOSED, demands.row().closure)
        demands.add("codeur:2")
        pages.result = openPage(status = DemandPageStatus.IN_PROGRESS)
        assertEquals(DemandReplyState.CLOSED, withPages.run(key = "codeur:2"))
        assertEquals(DemandClosure.IN_PROGRESS, demands.row("codeur:2").closure)
        assertTrue(writer.calls.isEmpty())
        assertEquals(PrepareDemandReply.Request.Closed, withPages.request("codeur:1", REQUEST_TEXT))
    }

    @Test
    fun `un projet retiré de Codeur est marqué fermé`() = runTest {
        pages.result = DemandPageResult.Gone
        assertEquals(DemandReplyState.CLOSED, withPages.run())
        assertEquals(DemandClosure.GONE, demands.row().closure)
    }

    @Test
    fun `une page illisible ou une description vide demande le texte à coller`() = runTest {
        pages.result = DemandPageResult.Unreadable("HTTP 503")
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.run())
        assertEquals(DemandReplyOutcome.NO_TEXT, demands.row().attempt.outcome)
        assertEquals(0, demands.row().attempt.attempts)
        assertEquals(WEDNESDAY_MORNING, demands.row().pageReadAt)

        demands.add("codeur:2")
        pages.result = openPage(description = "J'en ai pas.")
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.run(key = "codeur:2"))
        assertTrue(writer.calls.isEmpty())
    }

    @Test
    fun `un lecteur de page qui échoue rend la page illisible, et la lecture est notée`() = runTest {
        pages.failure = IllegalStateException("connexion coupée")
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.auto(demands.row()))
        assertEquals(WEDNESDAY_MORNING, demands.row().pageReadAt)
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.auto(demands.row()))
        assertEquals(listOf("codeur:1"), pages.reads)
    }

    @Test
    fun `l'erreur gardée tient sur une ligne courte`() = runTest {
        writer.failure = IllegalStateException("Réponse illisible du modèle\n" + "x".repeat(900))
        pasteOnly.run(REQUEST_TEXT)
        assertEquals("Réponse illisible du modèle", demands.row().attempt.error)
        writer.failure = IllegalStateException("y".repeat(900))
        pasteOnly.run(REQUEST_TEXT)
        assertEquals(DemandReplyLimits.ERROR_CHARS, demands.row().attempt.error!!.length)
    }

    @Test
    fun `une page déjà lue n'est pas relue par la préparation automatique`() = runTest {
        pages.result = DemandPageResult.Unreadable("HTTP 503")
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.auto(demands.row()))
        pages.result = openPage()
        assertEquals(DemandReplyState.NEEDS_TEXT, withPages.auto(demands.row()))
        assertEquals(listOf("codeur:1"), pages.reads)
    }

    @Test
    fun `un nouvel essai après un échec du rédacteur reprend la page gardée en mémoire`() = runTest {
        writer.failure = IllegalStateException("modèle indisponible")
        assertEquals(DemandReplyState.FAILED, withPages.auto(demands.row()))
        assertTrue(withPages.remembersPage("codeur:1"))
        writer.failure = null
        assertEquals(DemandReplyState.READY, withPages.auto(demands.row()))
        assertEquals(listOf("codeur:1"), pages.reads)
        assertTrue(!withPages.remembersPage("codeur:1"))
        assertNull(demands.row().attempt.outcome)
    }

    @Test
    fun `refaire à la main relit la page quand elle n'est plus en mémoire`() = runTest {
        withPages.run()
        withPages.run()
        assertEquals(listOf("codeur:1", "codeur:1"), pages.reads)
    }
}
