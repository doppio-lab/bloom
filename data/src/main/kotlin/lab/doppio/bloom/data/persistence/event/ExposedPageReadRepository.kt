package lab.doppio.bloom.data.persistence.event

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.PageRead
import lab.doppio.bloom.core.model.Retention
import lab.doppio.bloom.core.port.PageReadRepository
import lab.doppio.bloom.data.persistence.dbQuery
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert

/** Page reads, kept in the event journal under PAGE_READ. scripts/page-reads.sql reads them back. */
class ExposedPageReadRepository(private val clock: Clock = Clock.systemDefaultZone()) : PageReadRepository {

    override suspend fun record(accountId: AccountId, read: PageRead) {
        dbQuery {
            EventsTable.insert { it[type] = EventType.PAGE_READ.name; it[this.accountId] = accountId; it[payload] = read.toJson() }
        }
    }

    override suspend fun purgeOldPageReads(now: Instant?): Int = dbQuery {
        val limit = (now ?: clock.instant()).minus(Retention.PAGE_READ_DAYS, ChronoUnit.DAYS)
        EventsTable.deleteWhere { (EventsTable.type eq EventType.PAGE_READ.name) and EventsTable.occurredAt.less(limit) }
    }
}
