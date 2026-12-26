package lab.doppio.bloom.core.usecase

import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.scoring.ScoreReasons

/** The three parts of a score: fit (40 points), intent (50) and warm path (10). */
@Serializable
enum class ScorePart { TARGET, SIGNALS, LINK }

/** One reason of a score, ready to show under its part. [text] keeps the points: "+20 plaintes qualité (avis)". */
@Serializable
data class ScoreReason(val part: ScorePart, val text: String)

/**
 * Words the reasons stored with a score. Done at reading: a stored line is only rewritten when its account is scored
 * again, so the older ones would keep their internal codes.
 */
internal object ReadableReasons {
    private const val WARM_PATH_LABEL = "lien existant : "
    private val factReference = Regex("""\s*\[F:[^\]]*]""")
    private val signalCodes = SignalType.entries.associateBy { it.name.lowercase() }

    fun read(stored: String): ScoreReason {
        val points = stored.substringBefore(' ')
        val reason = stored.substringAfter(' ')
        return when {
            // First: what follows was typed by the owner and may look like anything
            reason.startsWith(ScoreReasons.WARM_PATH) ->
                ScoreReason(ScorePart.LINK, "$points $WARM_PATH_LABEL${reason.removePrefix(ScoreReasons.WARM_PATH)}")
            reason.startsWith(ScoreReasons.SIGNAL) -> {
                // A code that no longer exists is shown as stored, rather than lost from the sum
                val type = signalCodes[reason.removePrefix(ScoreReasons.SIGNAL)]
                ScoreReason(ScorePart.SIGNALS, if (type == null) stored else "$points ${OverviewLabels.signal(type).replaceFirstChar(Char::lowercase)}")
            }
            stored.startsWith(ScoreReasons.INTENT_CAPPED) -> ScoreReason(ScorePart.SIGNALS, stored)
            else -> ScoreReason(ScorePart.TARGET, stored.replace(factReference, ""))
        }
    }
}
