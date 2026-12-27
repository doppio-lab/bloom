package lab.doppio.bloom.agents

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.model.BloomTime
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.AgentRunRepository
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Adds up the tokens of every model call of a run: a tool-using agent makes many calls, and a structured call that
 * fails after the model answered has still been paid for. [Llm.call] looks it up in the coroutine context.
 */
class TokenCounter : AbstractCoroutineContextElement(TokenCounter) {
    private val input = AtomicInteger()
    private val output = AtomicInteger()

    fun add(inputTokens: Int, outputTokens: Int) {
        input.addAndGet(inputTokens)
        output.addAndGet(outputTokens)
    }

    val inputTokens: Int get() = input.get()
    val outputTokens: Int get() = output.get()

    companion object Key : CoroutineContext.Key<TokenCounter> {
        /** The counter of the run in progress, installed by [RunTracker.track]. */
        suspend fun current(): TokenCounter? = currentCoroutineContext()[TokenCounter]
    }
}

/** Mesure chaque exécution d'agent (durée, tokens, échec) dans agent_runs pour le dashboard. */
class RunTracker(
    private val agentRunRepo: AgentRunRepository,
    /** Tokens allowed per day, all agents together. 0: no limit. */
    private val dailyTokenBudget: Long = NO_TOKEN_LIMIT,
    private val zone: java.time.ZoneId = BloomTime.PARIS,
    private val clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
) {
    companion object {
        /** A daily budget of 0 means no limit. */
        const val NO_TOKEN_LIMIT = 0L

        /** The error of a run stopped from outside (server stopped, request given up): nothing went wrong in it. */
        const val CANCELLED = "Exécution annulée"
    }

    private val log = LoggerFactory.getLogger(javaClass)

    /** Refuses a new run once the day's budget is spent: the caller retries later, nothing is lost. */
    private suspend fun checkBudget(agent: String) {
        if (dailyTokenBudget <= 0) return
        val startOfDay = java.time.LocalDate.now(clock.withZone(zone)).atStartOfDay(zone).toInstant()
        val used = agentRunRepo.tokensSince(startOfDay)
        if (used >= dailyTokenBudget) throw TokenBudgetExceeded("Budget de $dailyTokenBudget tokens du jour atteint ($used) : $agent attend demain")
    }

    /**
     * One run of an agent, whatever its number of model calls: one row, with the tokens of all of them. Cancelled or
     * failed, its calls were paid for and count against the budget. The name of the agent goes with the run, for what
     * is logged during it.
     */
    suspend fun <T> track(agent: String, accountId: Long?, model: ModelId, block: suspend () -> T): T {
        checkBudget(agent)
        val counter = TokenCounter()
        val start = System.currentTimeMillis()

        // Written once and to the end: a run cancelled at that moment would leave no row, or a second one
        suspend fun record(success: Boolean, error: String?) = withContext(NonCancellable) {
            agentRunRepo.logAgentRun(agent, accountId, model.value, counter.inputTokens, counter.outputTokens, System.currentTimeMillis() - start, success, error)
        }

        val result = try {
            withContext(counter + CoroutineName(agent)) { block() }
        } catch (e: Exception) {
            if (currentCoroutineContext().isActive) {
                record(false, e.message)
                throw e
            }
            // The server may be stopping, with its database already closed: the cancellation still has to come out
            try {
                record(false, CANCELLED)
            } catch (failure: Exception) {
                log.warn("{} : exécution annulée non enregistrée, {} tokens échappent au budget ({})", agent, counter.inputTokens + counter.outputTokens, failure.toString())
            }
            currentCoroutineContext().ensureActive()
            throw e
        }
        record(true, null)
        return result
    }
}

class TokenBudgetExceeded(message: String) : AgentBudgetExceeded(message)
