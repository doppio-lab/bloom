package lab.doppio.bloom.core.usecase

import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrepareDemandRepliesTest {
    private val demands = FakeDemandReplyRepository()
    private val writer = FakeDemandReplyWriter()
    private val pages = FakeDemandPages()

    private fun batch(at: java.time.Instant = WEDNESDAY_MORNING, readPages: Boolean = true, prepare: PrepareDemandReply? = null): PrepareDemandReplies {
        val clock = clockAt(at)
        return PrepareDemandReplies(demands, prepare ?: PrepareDemandReply(demands, writer, clock, pages.takeIf { readPages }), clock, perTick = 2)
    }

    @Test
    fun `seules les demandes ouvertes sans réponse sont préparées, dans la limite par passage`() = runTest {
        listOf("codeur:1", "codeur:2", "codeur:3").forEach { demands.add(it) }
        val run = batch()
        assertEquals(2, run())
        assertEquals(listOf("codeur:1", "codeur:2"), writer.calls.map { it.first.key })
        assertEquals(1, run())
        assertEquals(0, run())
        assertEquals(3, writer.calls.size)
    }

    @Test
    fun `une demande fermée sur Codeur ne prend pas la place d'une réponse et n'est plus relue`() = runTest {
        listOf("codeur:1", "codeur:2", "codeur:3", "codeur:4").forEach { demands.add(it) }
        // The three oldest are closed on the platform, the last one is open
        val closed = setOf("codeur:1", "codeur:2", "codeur:3")
        val mixed = object : lab.doppio.bloom.core.port.DemandPages {
            override suspend fun read(demand: lab.doppio.bloom.core.model.Demand) =
                pages.read(demand).let { if (demand.key in closed) openPage(status = DemandPageStatus.CLOSED) else it }
        }
        val clock = clockAt(WEDNESDAY_MORNING)
        val run = PrepareDemandReplies(demands, PrepareDemandReply(demands, writer, clock, mixed), clock, perTick = 2)
        assertEquals(1, run())
        assertEquals(listOf("codeur:1", "codeur:2", "codeur:3", "codeur:4"), pages.reads)
        assertEquals(listOf("codeur:4"), writer.calls.map { it.first.key })
        assertEquals(0, run())
        assertEquals(4, pages.reads.size)
    }

    @Test
    fun `les lectures de pages d'un passage sont bornées, même si toutes les demandes sont fermées`() = runTest {
        (1..6).forEach { demands.add("codeur:$it") }
        pages.result = openPage(status = DemandPageStatus.CLOSED)
        val clock = clockAt(WEDNESDAY_MORNING)
        val run = PrepareDemandReplies(demands, PrepareDemandReply(demands, writer, clock, pages), clock, perTick = 2, pageReadsPerTick = 4)
        run()
        assertEquals(4, pages.reads.size)
        run()
        assertEquals(6, pages.reads.size)
    }

    @Test
    fun `une page illisible arrête le passage`() = runTest {
        listOf("codeur:1", "codeur:2").forEach { demands.add(it) }
        pages.result = lab.doppio.bloom.core.model.DemandPageResult.Unreadable("HTTP 403")
        val run = batch()
        run()
        assertEquals(listOf("codeur:1"), pages.reads)
        run()
        assertEquals(listOf("codeur:1", "codeur:2"), pages.reads)
    }

    @Test
    fun `une annonce trop courte demande son texte sans arrêter le passage`() = runTest {
        listOf("codeur:1", "codeur:2").forEach { demands.add(it) }
        val short = object : lab.doppio.bloom.core.port.DemandPages {
            override suspend fun read(demand: lab.doppio.bloom.core.model.Demand) =
                pages.read(demand).let { if (demand.key == "codeur:1") openPage(description = "J'en ai pas.") else it }
        }
        val clock = clockAt(WEDNESDAY_MORNING)
        assertEquals(1, PrepareDemandReplies(demands, PrepareDemandReply(demands, writer, clock, short), clock)())
        assertEquals(listOf("codeur:2"), writer.calls.map { it.first.key })
        assertEquals(DemandReplyOutcome.NO_TEXT, demands.row("codeur:1").attempt.outcome)
        assertNull(demands.row("codeur:1").attempt.error)
    }

    @Test
    fun `une demande préparée, fermée ou écartée pendant le passage n'est pas reprise`() = runTest {
        listOf("codeur:1", "codeur:2", "codeur:3").forEach { demands.add(it) }
        // The list was read before the owner pasted a text for the first, closed the second and dismissed the third
        val snapshot = demands.demandRows()
        val stale = object : lab.doppio.bloom.core.port.DemandReplyRepository by demands {
            override suspend fun demandRows(limit: Int) = snapshot
        }
        val clock = clockAt(WEDNESDAY_MORNING)
        val prepare = PrepareDemandReply(stale, writer, clock, pages)
        (prepare.request("codeur:1", REQUEST_TEXT) as PrepareDemandReply.Request.Accepted).run()
        demands.markClosed("codeur:2", lab.doppio.bloom.core.model.DemandClosure.CLOSED, WEDNESDAY_MORNING)
        demands.dismissed += "codeur:3"
        writer.calls.clear()

        assertEquals(0, PrepareDemandReplies(stale, prepare, clock, perTick = 5)())
        assertTrue(writer.calls.isEmpty())
        assertTrue(pages.reads.isEmpty())
    }

    @Test
    fun `sans lecteur de page, rien n'est préparé`() = runTest {
        demands.add()
        assertEquals(0, batch(readPages = false)())
        assertTrue(writer.calls.isEmpty())
    }

    @Test
    fun `une demande en échec attend une heure, puis deux`() = runTest {
        demands.add()
        writer.failure = IllegalStateException("modèle indisponible")
        val clock = clockAt(WEDNESDAY_MORNING)
        val prepare = PrepareDemandReply(demands, writer, clock, pages)
        fun at(minutes: Long) = batch(WEDNESDAY_MORNING.plus(Duration.ofMinutes(minutes)), prepare = prepare)

        at(0)()
        assertEquals(1, writer.calls.size)
        at(59)()
        assertEquals(1, writer.calls.size)
        // The fake stores the time of the try given by the use case clock (fixed), so waits count from the start
        at(60)()
        assertEquals(2, writer.calls.size)
        at(119)()
        assertEquals(2, writer.calls.size)
        at(120)()
        assertEquals(3, writer.calls.size)
    }

    @Test
    fun `après trois essais la préparation automatique abandonne`() = runTest {
        demands.add()
        writer.failure = IllegalStateException("modèle indisponible")
        val prepare = PrepareDemandReply(demands, writer, clockAt(WEDNESDAY_MORNING), pages)
        listOf(0L, 60, 120, 600, 6000).forEach { batch(WEDNESDAY_MORNING.plus(Duration.ofMinutes(it)), prepare = prepare)() }
        assertEquals(3, writer.calls.size)
        assertEquals(3, demands.row().attempt.attempts)
    }

    @Test
    fun `une réponse toujours vide est réessayée trois fois, puis plus`() = runTest {
        demands.add()
        writer.draft = writer.draft.copy(body = "")
        val prepare = PrepareDemandReply(demands, writer, clockAt(WEDNESDAY_MORNING), pages)
        val prepared = listOf(0L, 60, 120, 600, 6000).sumOf { batch(WEDNESDAY_MORNING.plus(Duration.ofMinutes(it)), prepare = prepare)() }
        assertEquals(0, prepared)
        assertEquals(3, writer.calls.size)
        assertEquals(1, pages.reads.size)
    }

    @Test
    fun `le premier échec du rédacteur arrête le passage`() = runTest {
        listOf("codeur:1", "codeur:2").forEach { demands.add(it) }
        writer.failure = IllegalStateException("modèle indisponible")
        batch()()
        assertEquals(listOf("codeur:1"), writer.calls.map { it.first.key })
        assertNull(demands.row("codeur:2").pageReadAt)
    }

    @Test
    fun `un budget de tokens épuisé arrête le passage sans compter d'essai`() = runTest {
        listOf("codeur:1", "codeur:2").forEach { demands.add(it) }
        writer.failure = AgentBudgetExceeded("Budget du jour atteint")
        val prepare = PrepareDemandReply(demands, writer, clockAt(WEDNESDAY_MORNING), pages)
        batch(prepare = prepare)()
        assertEquals(1, writer.calls.size)
        assertEquals(DemandReplyOutcome.BUDGET, demands.row("codeur:1").attempt.outcome)
        assertEquals(0, demands.row("codeur:1").attempt.attempts)
        // The next pass tries again at once: the budget costs no attempt and no new page read
        writer.failure = null
        assertEquals(2, batch(prepare = prepare)())
        assertEquals(listOf("codeur:1", "codeur:2"), pages.reads)
    }

    @Test
    fun `une demande en échec dont la page n'est plus en mémoire n'est pas reprise`() = runTest {
        demands.add()
        writer.failure = IllegalStateException("modèle indisponible")
        batch()()
        writer.failure = null
        // A new use case stands for a restart: the page read before is gone
        assertEquals(0, batch(WEDNESDAY_MORNING.plus(Duration.ofMinutes(600)))())
        assertEquals(listOf("codeur:1"), pages.reads)
    }

    @Test
    fun `deux passages ne se chevauchent pas`() = runTest {
        demands.add()
        writer.gate = CompletableDeferred()
        val run = batch()
        val first = launch { run() }
        runCurrent()
        assertEquals(0, run())
        writer.gate!!.complete(Unit)
        first.join()
        assertEquals(1, writer.calls.size)
        assertNotNull(demands.row().reply)
    }
}
