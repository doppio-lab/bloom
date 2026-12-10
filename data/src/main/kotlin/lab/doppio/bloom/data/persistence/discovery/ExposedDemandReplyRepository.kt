package lab.doppio.bloom.data.persistence.discovery

import java.time.Instant
import kotlinx.serialization.builtins.ListSerializer
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyAttempt
import lab.doppio.bloom.core.model.DemandReplyBasis
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.port.DemandReplyRepository
import lab.doppio.bloom.core.port.DemandRow
import lab.doppio.bloom.data.persistence.dbQuery
import lab.doppio.bloom.data.persistence.decodeList
import lab.doppio.bloom.data.persistence.encode
import lab.doppio.bloom.data.persistence.json
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

class ExposedDemandReplyRepository : DemandReplyRepository {
    private val findings = ListSerializer(DemandFinding.serializer())

    private val demandsWithReply get() = DemandsTable.join(DemandRepliesTable, JoinType.LEFT, DemandsTable.key, DemandRepliesTable.demandKey)

    override suspend fun demandRows(limit: Int): List<DemandRow> = dbQuery {
        demandsWithReply.selectAll().where { DemandsTable.dismissedAt.isNull() }
            .orderBy(DemandsTable.publishedAt, SortOrder.DESC_NULLS_LAST).limit(limit).map(::toRow)
    }

    override suspend fun demandRow(key: String): DemandRow? = dbQuery {
        demandsWithReply.selectAll().where { (DemandsTable.key eq key) and DemandsTable.dismissedAt.isNull() }.firstOrNull()?.let(::toRow)
    }

    override suspend fun saveReply(reply: DemandReply) {
        dbQuery {
            DemandRepliesTable.upsert {
                it[demandKey] = reply.demandKey; it[understanding] = reply.understanding; it[angle] = reply.angle; it[body] = reply.body
                it[cautions] = reply.cautions.encode(); it[referenceKey] = reply.referenceKey; it[guardReport] = reply.guardReport.encode()
                it[basis] = reply.basis.name; it[createdAt] = Instant.parse(reply.createdAt)
                it[research] = json.encodeToString(findings, reply.research)
            }
            DemandsTable.update({ DemandsTable.key eq reply.demandKey }) {
                it[replyAttempts] = 0; it[replyAttemptedAt] = null; it[replyOutcome] = null; it[replyError] = null
            }
        }
    }

    override suspend fun recordAttempt(key: String, outcome: DemandReplyOutcome, error: String?, counts: Boolean, at: Instant) {
        dbQuery {
            val before = DemandsTable.selectAll().where { DemandsTable.key eq key }.firstOrNull()?.get(DemandsTable.replyAttempts) ?: return@dbQuery
            DemandsTable.update({ DemandsTable.key eq key }) {
                it[replyAttempts] = before + if (counts) 1 else 0; it[replyAttemptedAt] = at; it[replyOutcome] = outcome.name; it[replyError] = error
            }
        }
    }

    override suspend fun markPageRead(key: String, at: Instant) {
        dbQuery { DemandsTable.update({ DemandsTable.key eq key }) { it[pageReadAt] = at } }
    }

    override suspend fun markClosed(key: String, closure: DemandClosure, at: Instant) {
        dbQuery { DemandsTable.update({ DemandsTable.key eq key }) { it[closedAs] = closure.name; it[closedAt] = at } }
    }

    private fun toRow(row: ResultRow): DemandRow {
        val demand = row.toDemand()
        val reply = row.getOrNull(DemandRepliesTable.demandKey)?.let {
            DemandReply(
                demandKey = demand.key, understanding = row[DemandRepliesTable.understanding], angle = row[DemandRepliesTable.angle],
                body = row[DemandRepliesTable.body], cautions = row[DemandRepliesTable.cautions].decodeList(),
                referenceKey = row[DemandRepliesTable.referenceKey], guardReport = row[DemandRepliesTable.guardReport].decodeList(),
                basis = DemandReplyBasis.valueOf(row[DemandRepliesTable.basis]), createdAt = row[DemandRepliesTable.createdAt].toString(),
                research = runCatching { json.decodeFromString(findings, row[DemandRepliesTable.research]) }.getOrDefault(emptyList()),
            )
        }
        val attempt = DemandReplyAttempt(
            attempts = row[DemandsTable.replyAttempts], lastAt = row[DemandsTable.replyAttemptedAt],
            outcome = row[DemandsTable.replyOutcome]?.let { name -> runCatching { DemandReplyOutcome.valueOf(name) }.getOrNull() },
            error = row[DemandsTable.replyError],
        )
        val closure = row[DemandsTable.closedAs]?.let { name -> runCatching { DemandClosure.valueOf(name) }.getOrDefault(DemandClosure.CLOSED) }
        return DemandRow(demand, reply, attempt, closure, row[DemandsTable.pageReadAt])
    }
}
