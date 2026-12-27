package lab.doppio.bloom.core.usecase

import kotlinx.serialization.Serializable

/** No research runs any more today: the token budget of the day is spent. */
@Serializable
data class ResearchPaused(
    /** The whole queue, dossiers out of date included, not only what the next batch takes. 0 when no account waits. */
    val accountsWaiting: Int,
    val tokensUsed: Long,
    val tokenBudget: Long,
)

/**
 * Says whether the research waits for the budget to come back, and how many accounts wait with it. Computed when
 * asked and stored nowhere: it goes away by itself at midnight, or as soon as the budget is raised.
 */
class GetResearchPause(private val budget: DailyTokenBudget, private val queue: ResearchQueue) {
    suspend operator fun invoke(): ResearchPaused? = budget.spent()?.let { ResearchPaused(queue().size, it.tokensUsed, it.tokenBudget) }
}
