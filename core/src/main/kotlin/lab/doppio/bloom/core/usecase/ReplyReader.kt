package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.model.InboundMail
import lab.doppio.bloom.core.model.ReplyClassification
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.port.ReplyClassifier
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Asks the model what a reply says, without asking for ever: a message it fails to read is tried again later and later,
 * over a day, then handed to a person as [ReplyIntent.OTHER].
 *
 * The attempts are kept in memory: a restart starts them again.
 */
internal class ReplyReader(private val classifier: ReplyClassifier, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    private class Progress {
        var failures = 0
        var nextAttempt: Instant = Instant.MIN
        /** Kept until the reply is recorded: a database failure must not pay the model a second time. */
        var result: ReplyClassification? = null
    }

    private val progress = mutableMapOf<String, Progress>()

    /** Null while the message waits for its next attempt. */
    suspend fun read(mail: InboundMail, accountId: Long?): ReplyClassification? {
        val p = progress.getOrPut(mail.key) { Progress() }
        if (p.result == null && clock.instant() >= p.nextAttempt) p.result = attempt(mail, accountId, p)
        return p.result
    }

    /** The reply is recorded: nothing left to remember. */
    fun forget(key: String) { progress -= key }

    private suspend fun attempt(mail: InboundMail, accountId: Long?, p: Progress): ReplyClassification? =
        try {
            classifier.classify(mail.subject, mail.body, accountId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val delay = DELAYS.getOrNull(p.failures++)
            if (delay == null) {
                log.warn("Réponse non classée après ${p.failures} essais, donnée à lire : ${mail.key}", e)
                ReplyClassification(ReplyIntent.OTHER, 0.0, null, null, UseCaseMessages.UNREAD_REPLY_SUMMARY, null)
            } else {
                p.nextAttempt = clock.instant() + delay
                log.warn("Réponse non classée (essai ${p.failures} sur ${DELAYS.size + 1}), relue à partir de ${p.nextAttempt} : ${mail.key}", e)
                null
            }
        }

    private companion object {
        /** Wait after each failure: six attempts over a day, long enough for an outage of the provider. */
        val DELAYS: List<Duration> = listOf(
            Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(6), Duration.ofHours(15),
        )
    }
}
