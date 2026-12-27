package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.scoring.ScoreTiers
import org.slf4j.LoggerFactory

/**
 * Les comptes au-dessus de 45 sans dossier (ni dossier "aucune offre ne convient") passent en premier, puis les dossiers plus vieux que le délai de péremption (14 jours par défaut).
 * L'agent coûte des tokens : on ne l'utilise que là où le score déterministe dit que ça vaut le coup.
 * One batch at a time: the list is read at the start, so a second batch (the button during the night run) would
 * research the same accounts again.
 */
class ResearchBatch(
    private val accountRepo: AccountRepository,
    private val factRepo: FactRepository,
    private val research: ResearchOnce,
    private val clock: Clock,
    private val budget: Int = DEFAULT_BATCH_SIZE,
    private val staleAfterDays: Long = DEFAULT_STALE_DAYS,
) {
    companion object {
        const val DEFAULT_BATCH_SIZE = 25
        const val DEFAULT_STALE_DAYS = 14L
    }

    private val log = LoggerFactory.getLogger(javaClass)

    private val running = AtomicBoolean(false)

    suspend operator fun invoke() {
        if (!running.compareAndSet(false, true)) return log.info("Recherche déjà en cours, demande ignorée")
        try { researchDue() } finally { running.set(false) }
    }

    private suspend fun researchDue() {
        val stale = clock.instant().minus(staleAfterDays, ChronoUnit.DAYS)
        val dossiers = accountRepo.accountsByScore(Limits.ALL_ACCOUNTS).filter { it.score >= ScoreTiers.NURTURE }.associateWith { factRepo.dossier(it.account.id) }
        // A dossier that found no offer to sell is not researched again until a human asks. The verdict is a filter here,
        // never a score term: the score stays computed by code alone
        val rows = dossiers.filterValues { it?.noFit != true }.keys.toList()
        val withoutDossier = rows.filter { dossiers[it] == null }
        val staleOnes = rows.filter { it !in withoutDossier && (it.refreshedAt == null || Instant.parse(it.refreshedAt) < stale) }
        val due = (withoutDossier + staleOnes).take(budget)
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
