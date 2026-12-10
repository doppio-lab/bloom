package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandFindingKind
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyAttempt
import lab.doppio.bloom.core.model.DemandReplyBasis
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.discovery.DemandRepliesTable
import lab.doppio.bloom.data.persistence.discovery.DemandsTable
import lab.doppio.bloom.data.persistence.discovery.ExposedDemandReplyRepository
import lab.doppio.bloom.data.persistence.discovery.ExposedDiscoveryStateRepository
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DemandReplyRepositoryTest {
    private val discovery = ExposedDiscoveryStateRepository()
    private val replies = ExposedDemandReplyRepository()
    private val at = Instant.parse("2026-11-04T09:00:00Z")

    private fun demand(key: String, publishedAt: String? = "2026-11-03T09:00:00Z") =
        Demand(key, "Codeur", "Appli de réservation", "https://www.codeur.com/projects/1-appli", "1 000 € à 10 000 €", listOf("Application mobile"), publishedAt)

    private fun reply(key: String, body: String = "Bonjour, une question ?") = DemandReply(
        key, "Un réseau de salles veut une app.", "Commencer hors ligne.", body, listOf("La demande cite Flutter, que Doppio ne pratique pas"),
        "playguide", listOf("[WARN] exclamation : ton trop vendeur"), DemandReplyBasis.PASTED, "2026-11-04T09:00:00Z",
        listOf(
            DemandFinding(DemandFindingKind.APP, "« Resa Sport » (Resa SAS) : 4,6/5 sur 12345 avis", "https://apps.apple.com/fr/app/id1"),
            DemandFinding(DemandFindingKind.WEB, "resamania.com", "https://www.resamania.com/api"),
        ),
    )

    @BeforeTest
    fun clean() = TestDatabase.reset()

    @Test
    fun `une réponse enregistrée est relue avec sa demande`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        discovery.saveDemand(demand("codeur:2", publishedAt = "2026-11-04T08:00:00Z"))
        replies.saveReply(reply("codeur:1"))

        val rows = replies.demandRows()
        assertEquals(listOf("codeur:2", "codeur:1"), rows.map { it.demand.key }, "newest first")
        assertNull(rows.first().reply)
        assertEquals(reply("codeur:1"), rows.last().reply)
        assertEquals(demand("codeur:1"), rows.last().demand)
        assertEquals(reply("codeur:1"), replies.demandRow("codeur:1")!!.reply)
        assertNull(replies.demandRow("codeur:404"))
    }

    @Test
    fun `le contenu montré au rédacteur n'est jamais enregistré avec un constat`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        val withExcerpt = reply("codeur:1").copy(research = listOf(DemandFinding(DemandFindingKind.CITED_PAGE, "Notre salle", "https://exemple.fr", excerpt = "Texte de la page")))
        replies.saveReply(withExcerpt)
        assertEquals(listOf(DemandFinding(DemandFindingKind.CITED_PAGE, "Notre salle", "https://exemple.fr")), replies.demandRow("codeur:1")!!.reply!!.research)
        assertEquals(false, dbQuery { DemandRepliesTable.selectAll().single()[DemandRepliesTable.research] }.contains("Texte de la page"))
    }

    @Test
    fun `refaire une réponse remplace la précédente`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        replies.saveReply(reply("codeur:1"))
        replies.saveReply(reply("codeur:1", body = "Autre version ?").copy(basis = DemandReplyBasis.PAGE, referenceKey = null, cautions = emptyList()))
        val stored = replies.demandRow("codeur:1")!!.reply!!
        assertEquals("Autre version ?", stored.body)
        assertEquals(DemandReplyBasis.PAGE, stored.basis)
        assertNull(stored.referenceKey)
        assertEquals(1, dbQuery { DemandRepliesTable.selectAll().count() })
    }

    @Test
    fun `la purge des demandes de plus de 90 jours emporte leurs réponses`() = runTest {
        discovery.saveDemand(demand("codeur:old"))
        discovery.saveDemand(demand("codeur:new"))
        replies.saveReply(reply("codeur:old"))
        replies.saveReply(reply("codeur:new"))
        dbQuery { DemandsTable.update({ DemandsTable.key eq "codeur:old" }) { it[createdAt] = Instant.now().minus(91, ChronoUnit.DAYS) } }

        assertEquals(1, discovery.purgeOldDemands())
        assertEquals(listOf("codeur:new"), dbQuery { DemandRepliesTable.selectAll().map { it[DemandRepliesTable.demandKey] } })
    }

    @Test
    fun `un essai en échec est compté et daté, une réponse enregistrée remet le compteur à zéro`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        assertEquals(DemandReplyAttempt(), replies.demandRow("codeur:1")!!.attempt)
        replies.recordAttempt("codeur:1", DemandReplyOutcome.WRITER_FAILED, "modèle indisponible", counts = true, at = at)
        replies.recordAttempt("codeur:1", DemandReplyOutcome.WRITER_FAILED, "encore", counts = true, at = at.plusSeconds(60))
        assertEquals(DemandReplyAttempt(2, at.plusSeconds(60), DemandReplyOutcome.WRITER_FAILED, "encore"), replies.demandRow("codeur:1")!!.attempt)

        replies.saveReply(reply("codeur:1"))
        assertEquals(DemandReplyAttempt(), replies.demandRow("codeur:1")!!.attempt)
    }

    @Test
    fun `un budget épuisé est noté sans compter d'essai`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        replies.recordAttempt("codeur:1", DemandReplyOutcome.BUDGET, "Budget du jour atteint", counts = false, at = at)
        assertEquals(DemandReplyAttempt(0, at, DemandReplyOutcome.BUDGET, "Budget du jour atteint"), replies.demandRow("codeur:1")!!.attempt)
        // An unknown demand is ignored rather than created
        replies.recordAttempt("codeur:404", DemandReplyOutcome.BUDGET, null, counts = false, at = at)
        assertEquals(1, replies.demandRows().size)
    }

    @Test
    fun `une demande écartée n'apparaît plus`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        replies.saveReply(reply("codeur:1"))
        discovery.dismissDemand("codeur:1")
        assertEquals(emptyList(), replies.demandRows())
        assertNull(replies.demandRow("codeur:1"))
    }

    @Test
    fun `une demande fermée garde la raison et la date de lecture de la page`() = runTest {
        discovery.saveDemand(demand("codeur:1"))
        assertNull(replies.demandRow("codeur:1")!!.closure)
        assertNull(replies.demandRow("codeur:1")!!.pageReadAt)
        replies.markPageRead("codeur:1", at)
        replies.markClosed("codeur:1", DemandClosure.IN_PROGRESS, at)
        val row = replies.demandRow("codeur:1")!!
        assertEquals(DemandClosure.IN_PROGRESS, row.closure)
        assertEquals(at, row.pageReadAt)
        assertEquals(at, dbQuery { DemandsTable.selectAll().single()[DemandsTable.closedAt] })
        // Still listed: the card says it is closed until the owner dismisses it
        assertEquals(listOf("codeur:1"), replies.demandRows().map { it.demand.key })
    }

    @Test
    fun `la limite garde les demandes les plus récentes`() = runTest {
        discovery.saveDemand(demand("codeur:1", publishedAt = "2026-11-01T09:00:00Z"))
        discovery.saveDemand(demand("codeur:2", publishedAt = "2026-11-02T09:00:00Z"))
        discovery.saveDemand(demand("codeur:3", publishedAt = null))
        assertEquals(listOf("codeur:2", "codeur:1"), replies.demandRows(limit = 2).map { it.demand.key })
    }
}
