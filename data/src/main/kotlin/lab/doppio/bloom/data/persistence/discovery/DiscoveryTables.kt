package lab.doppio.bloom.data.persistence.discovery

import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.data.persistence.decodeList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp

internal object DiscoverySeenTable : Table("discovery_seen") {
    val key = text("key")
    val kept = bool("kept")
    val reason = text("reason").nullable()
    val checkedAt = timestamp("checked_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(key)
}

internal object DemandsTable : Table("demands") {
    val key = text("key")
    // Named origin: Table already exposes a `source` member (ColumnSet.source)
    val origin = text("source")
    val title = text("title")
    val url = text("url")
    val budget = text("budget").nullable()
    val categories = text("categories").default("[]")
    val publishedAt = timestamp("published_at").nullable()
    val dismissedAt = timestamp("dismissed_at").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val replyAttempts = integer("reply_attempts").default(0)
    val replyAttemptedAt = timestamp("reply_attempted_at").nullable()
    val replyOutcome = text("reply_outcome").nullable()
    val replyError = text("reply_error").nullable()
    val closedAt = timestamp("closed_at").nullable()
    val closedAs = text("closed_as").nullable()
    val pageReadAt = timestamp("page_read_at").nullable()
    override val primaryKey = PrimaryKey(key)
}

internal fun ResultRow.toDemand() = Demand(
    this[DemandsTable.key], this[DemandsTable.origin], this[DemandsTable.title], this[DemandsTable.url], this[DemandsTable.budget],
    this[DemandsTable.categories].decodeList(), this[DemandsTable.publishedAt]?.toString(),
)

/** The foreign key to demands (ON DELETE CASCADE) lives in the migration only, like the other tables here. */
internal object DemandRepliesTable : Table("demand_replies") {
    val demandKey = text("demand_key")
    val understanding = text("understanding")
    val angle = text("angle")
    val body = text("body")
    val cautions = text("cautions").default("[]")
    val referenceKey = text("reference_key").nullable()
    val guardReport = text("guard_report").default("[]")
    val basis = text("basis")
    val research = text("research").default("[]")
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(demandKey)
}

internal object AccountJobBoardsTable : Table("job_boards") {
    val accountId = long("account_id")
    val provider = text("provider").nullable()
    val token = text("token").nullable()
    val checkedAt = timestamp("checked_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(accountId)
}
