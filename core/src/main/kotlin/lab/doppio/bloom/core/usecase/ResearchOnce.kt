package lab.doppio.bloom.core.usecase

import java.util.concurrent.ConcurrentHashMap
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.Researcher
import org.slf4j.LoggerFactory

/**
 * Research on one account at a time, whoever asks (the nightly batch, the discovery button, an account page): a second
 * request made meanwhile would pay the model twice for the same dossier, so it is dropped.
 */
class ResearchOnce(private val researcher: Researcher) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val running = ConcurrentHashMap.newKeySet<AccountId>()

    /** False when this account is already being researched. */
    suspend operator fun invoke(accountId: AccountId): Boolean {
        if (!running.add(accountId)) {
            log.info("Recherche déjà en cours pour le compte $accountId, demande ignorée")
            return false
        }
        try {
            researcher.research(accountId)
        } finally {
            running.remove(accountId)
        }
        return true
    }
}
