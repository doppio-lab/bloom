package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.sync.Mutex
import lab.doppio.bloom.core.model.DemandReplyLimits
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.model.DemandReplyState
import lab.doppio.bloom.core.port.DemandReplyRepository
import lab.doppio.bloom.core.port.DemandRow

/**
 * Prepares, at each scheduler pass, the replies of the open demands that have none. Only when page reading is
 * on: without it there is no text to write from and the owner pastes it. Bounded on every side: [perTick]
 * replies and [pageReadsPerTick] demands per pass, one page read per demand, a wait that doubles after a failure, three tries at most, and a
 * pass that stops at the first failure so an outage costs one call. The page of a demand lives in memory only,
 * so a restart ends its automatic tries: the owner tries again by hand.
 */
class PrepareDemandReplies(
    private val demands: DemandReplyRepository,
    private val prepare: PrepareDemandReply,
    private val clock: Clock,
    private val perTick: Int = DemandReplyLimits.DEFAULT_PER_TICK,
    private val pageReadsPerTick: Int = DemandReplyLimits.PAGE_READS_PER_TICK,
) {
    /** One pass at a time: two passes would read the same page and write the same reply twice. */
    private val pass = Mutex()

    /** Returns how many replies were prepared. */
    suspend operator fun invoke(): Int {
        if (!prepare.readsPages || !pass.tryLock()) return 0
        try {
            val now = clock.instant()
            var prepared = 0
            var handled = 0
            for (listed in demands.demandRows().filter { due(it, now) }) {
                // A pass writes [perTick] replies at most. A demand found closed costs no reply, only a page read:
                // those are bounded on their own, so a backlog of closed demands does not hold back the open ones
                if (prepared >= perTick || handled >= pageReadsPerTick) break
                // The list is a snapshot: since it was read, the owner may have pasted a text or dismissed the demand
                val row = demands.demandRow(listed.demand.key)?.takeIf { due(it, now) } ?: continue
                handled++
                when (prepare.auto(row)) {
                    DemandReplyState.READY -> prepared++
                    // A writer that fails ends the pass: an outage costs one call
                    DemandReplyState.FAILED -> break
                    // So does a page that could not be read: a platform that blocks us gets one request. A request
                    // that says too little is not an outage: the next demand is prepared
                    DemandReplyState.NEEDS_TEXT -> if (demands.demandRow(row.demand.key)?.attempt?.error != null) break
                    else -> {}
                }
            }
            return prepared
        } finally {
            pass.unlock()
        }
    }

    private fun due(row: DemandRow, now: Instant): Boolean {
        if (row.closure != null || row.reply != null) return false
        val attempt = row.attempt
        return when (attempt.outcome) {
            null -> row.pageReadAt == null
            // Nothing to write from: only a pasted text can help
            DemandReplyOutcome.NO_TEXT -> false
            // The budget may be back; the page read before is needed, a second read is not allowed
            DemandReplyOutcome.BUDGET -> prepare.remembersPage(row.demand.key)
            DemandReplyOutcome.WRITER_FAILED -> prepare.remembersPage(row.demand.key) &&
                attempt.attempts < DemandReplyLimits.MAX_AUTO_ATTEMPTS &&
                !now.isBefore(retryAt(attempt.attempts, attempt.lastAt ?: now))
        }
    }

    private fun retryAt(attempts: Int, lastAt: Instant): Instant =
        lastAt.plus(DemandReplyLimits.BACKOFF_BASE_MINUTES shl (attempts - 1).coerceAtLeast(0), ChronoUnit.MINUTES)
}
