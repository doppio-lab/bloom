package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.PageRead

/**
 * What became of each page asked to a company site, kept for one question: how many accounts have a page that only a
 * browser can read. A measurement, never a figure of the dashboard.
 */
interface PageReadRepository {
    suspend fun record(accountId: AccountId, read: PageRead)

    /** Drops the reads older than [lab.doppio.bloom.core.model.Retention.PAGE_READ_DAYS]. [now] defaults to the clock. */
    suspend fun purgeOldPageReads(now: Instant? = null): Int
}
