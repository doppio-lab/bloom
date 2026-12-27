package lab.doppio.bloom.agents

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.AgentRunRepository
import lab.doppio.bloom.core.usecase.DailyTokenBudget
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
    private val budget: DailyTokenBudget,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Refuses a new run once the day's budget is spent: the caller retries later, nothing is lost. */
    private suspend fun checkBudget(agent: String) {
        val spent = budget.spent() ?: return
        throw TokenBudgetExceeded("Budget de ${spent.tokenBudget} tokens du jour atteint (${spent.tokensUsed}) : $agent attend demain")
    }

    /**
     * One run of an agent, whatever its number of model calls: one row, with the tokens of all of them. Cancelled or
     * failed, its calls were paid for and count against the budget. The name of the agent goes with the run, for what
     * is logged during it.
     *
     * @param evenOverBudget the run starts even when the day's budget is spent. Its tokens still count, for the others.
     */
    suspend fun <T> track(agent: String, accountId: Long?, model: ModelId, evenOverBudget: Boolean = false, block: suspend () -> T): T {
        if (!evenOverBudget) checkBudget(agent)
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
                record(false, AgentRunRepository.CANCELLED)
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
