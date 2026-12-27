package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.LocalDate
import lab.doppio.bloom.core.model.BloomTime
import lab.doppio.bloom.core.port.AgentRunRepository

/**
 * The tokens all agents together may use in a day, which starts at midnight in Paris. The one place that says whether
 * the day's budget is spent: what refuses a run and what the page shows ask here, so they cannot disagree.
 *
 * Once it is spent, only the replies of prospects are still classified. Those tokens count here too, so the day can end
 * above the limit.
 */
class DailyTokenBudget(
    private val agentRunRepo: AgentRunRepository,
    /** [NO_LIMIT] (0): never spent. */
    private val limit: Long,
    private val clock: Clock,
) {
    data class Spent(val tokensUsed: Long, val tokenBudget: Long)

    /** Null while any run may start. */
    suspend fun spent(): Spent? {
        if (limit <= NO_LIMIT) return null
        val startOfDay = LocalDate.now(clock.withZone(BloomTime.PARIS)).atStartOfDay(BloomTime.PARIS).toInstant()
        val used = agentRunRepo.tokensSince(startOfDay)
        return if (used >= limit) Spent(used, limit) else null
    }

    companion object {
        const val NO_LIMIT = 0L
    }
}
