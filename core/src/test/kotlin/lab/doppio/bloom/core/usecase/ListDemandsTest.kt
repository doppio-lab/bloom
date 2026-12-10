package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.model.DemandReplyDraft
import lab.doppio.bloom.core.model.DemandReplyState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListDemandsTest {
    private val demands = FakeDemandReplyRepository()
    private val writer = FakeDemandReplyWriter()
    private val pages = FakeDemandPages()
    private val clock = clockAt(WEDNESDAY_MORNING)

    private suspend fun PrepareDemandReply.run(key: String, text: String? = REQUEST_TEXT) =
        assertIs<PrepareDemandReply.Request.Accepted>(request(key, text)).run()

    @Test
    fun `chaque demande porte son état, prête, texte à coller, en échec`() = runTest {
        listOf("codeur:1", "codeur:2", "codeur:3").forEach { demands.add(it) }
        val prepare = PrepareDemandReply(demands, writer, clock)
        writer.draft = DemandReplyDraft("u", "a", "Bonjour ?", referenceKey = "playguide")
        prepare.run("codeur:1")
        writer.failure = IllegalStateException("modèle indisponible")
        prepare.run("codeur:3")

        val views = ListDemands(demands, prepare)().associateBy { it.demand.key }
        val ready = views.getValue("codeur:1")
        assertEquals(DemandReplyState.READY, ready.state)
        assertEquals("Bonjour ?", ready.reply!!.body)
        assertEquals("PlayGuide", ready.referenceClient)
        assertEquals(false, ready.canReadPage)
        assertEquals(DemandReplyState.NEEDS_TEXT, views.getValue("codeur:2").state)
        assertNull(views.getValue("codeur:2").reply)
        val failed = views.getValue("codeur:3")
        assertEquals(DemandReplyState.FAILED, failed.state)
        assertEquals("modèle indisponible", failed.error)
    }

    @Test
    fun `une réponse gardée après un nouvel échec reste prête, avec l'erreur`() = runTest {
        demands.add()
        val prepare = PrepareDemandReply(demands, writer, clock)
        prepare.run("codeur:1")
        writer.failure = IllegalStateException("modèle indisponible")
        prepare.run("codeur:1")
        val view = ListDemands(demands, prepare)().single()
        assertEquals(DemandReplyState.READY, view.state)
        assertEquals("modèle indisponible", view.error)
    }

    @Test
    fun `une préparation en cours est signalée`() = runTest {
        demands.add()
        val prepare = PrepareDemandReply(demands, writer, clock)
        writer.gate = CompletableDeferred()
        val accepted = assertIs<PrepareDemandReply.Request.Accepted>(prepare.request("codeur:1", REQUEST_TEXT))
        val job = launch { accepted.run() }
        runCurrent()
        assertTrue(ListDemands(demands, prepare)().single().running)
        writer.gate!!.complete(Unit)
        job.join()
        assertTrue(!ListDemands(demands, prepare)().single().running)
    }

    @Test
    fun `une demande fermée ou en attente du prochain passage porte son état`() = runTest {
        listOf("codeur:1", "codeur:2", "codeur:3").forEach { demands.add(it) }
        val prepare = PrepareDemandReply(demands, writer, clock, pages)
        pages.result = openPage(status = DemandPageStatus.IN_PROGRESS)
        prepare.run("codeur:1", text = null)
        pages.result = DemandPageResult.Unreadable("HTTP 503")
        prepare.run("codeur:3", text = null)

        val views = ListDemands(demands, prepare)().associateBy { it.demand.key }
        assertEquals(DemandReplyState.CLOSED, views.getValue("codeur:1").state)
        assertEquals(DemandClosure.IN_PROGRESS, views.getValue("codeur:1").closedAs)
        assertEquals(DemandReplyState.PREPARING, views.getValue("codeur:2").state)
        assertEquals(true, views.getValue("codeur:2").canReadPage)
        assertEquals(false, views.getValue("codeur:2").running)
        assertEquals(DemandReplyState.NEEDS_TEXT, views.getValue("codeur:3").state)
    }
}
