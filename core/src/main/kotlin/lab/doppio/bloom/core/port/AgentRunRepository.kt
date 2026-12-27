package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.AccountId

/** One row per LLM call: tokens, duration, outcome. */
interface AgentRunRepository {
    suspend fun logAgentRun(agent: String, accountId: AccountId?, model: String, inTok: Int, outTok: Int, durationMs: Long, success: Boolean, error: String?)

    /** Input plus output tokens of every agent run since [since]. */
    suspend fun tokensSince(since: Instant): Long

    /** Usage per agent. A run stopped from outside ([CANCELLED]) counts as a run, with its tokens, but not as a failure. */
    suspend fun agentStats(since: Instant): List<AgentStats>

    companion object {
        /**
         * The error of a run stopped from outside (server stopped, request given up): nothing went wrong in it.
         * Stored as is and read back by [agentStats]: with another text, the rows already written would count as failures.
         */
        const val CANCELLED = "Exécution annulée"
    }
}
