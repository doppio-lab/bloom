package lab.doppio.bloom.core.usecase

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import org.slf4j.LoggerFactory

/**
 * Researches the first [batchSize] accounts of the [ResearchQueue].
 * One batch at a time: the list is read at the start, so a second batch (the button during the night run) would
 * research the same accounts again.
 */
class ResearchBatch(
    private val queue: ResearchQueue,
    private val research: ResearchOnce,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
) {
    companion object {
        const val DEFAULT_BATCH_SIZE = 25
    }

    private val log = LoggerFactory.getLogger(javaClass)

    private val running = AtomicBoolean(false)

    suspend operator fun invoke() {
        if (!running.compareAndSet(false, true)) return log.info("Recherche déjà en cours, demande ignorée")
        try { researchDue() } finally { running.set(false) }
    }

    private suspend fun researchDue() {
        val due = queue().take(batchSize)
        due.forEachIndexed { done, row ->
            runCatching { research(row.account.id) }.onFailure {
                if (it is CancellationException) throw it
                // The next accounts would be refused too. Not a failure of the batch: tomorrow's finds them all again
                if (it is AgentBudgetExceeded) return log.warn("Recherche arrêtée, {} compte(s) en attente : {}", due.size - done, it.message)
                log.warn("Recherche échouée : ${row.account.name}", it)
            }
        }
    }
}
