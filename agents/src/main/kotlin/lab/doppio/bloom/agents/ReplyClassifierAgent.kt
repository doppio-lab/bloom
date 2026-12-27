package lab.doppio.bloom.agents

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.ReplyClassification
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.port.ReplyClassifier
import java.time.Clock
import java.time.LocalDate

/**
 * Classifieur de réponses. Modèle rapide, sortie structurée.
 * Les décisions qui comptent (arrêt de séquence, opposition) sont prises par le code, pas par le LLM.
 */
class ReplyClassifierAgent(private val llm: Llm, private val tracker: RunTracker, private val clock: Clock = Clock.systemDefaultZone()) : ReplyClassifier {

    @Serializable
    @SerialName("ReplyClassification")
    data class Classification(
        @Described(OutputTexts.CLASSIFICATION_INTENT)
        val intent: String,
        @Described(OutputTexts.CLASSIFICATION_CONFIDENCE)
        val confidence: Double,
        @Described(OutputTexts.CLASSIFICATION_FOLLOW_UP)
        val followUpOn: String,
        @Described(OutputTexts.CLASSIFICATION_REFERRAL)
        val referral: String,
        @Described(OutputTexts.CLASSIFICATION_SUMMARY)
        val summary: String,
        @Described(OutputTexts.CLASSIFICATION_SUGGESTED_REPLY)
        val suggestedReply: String,
    )

    override suspend fun classify(subject: String?, body: String, accountId: Long?): ReplyClassification {
        val today = LocalDate.now(clock)
        val trimmed = trimQuoted(body)
        if (isHardStop(trimmed)) {
            return ReplyClassification(ReplyIntent.UNSUBSCRIBE, 1.0, null, null, OutputTexts.KEYWORD_STOP_SUMMARY, null)
        }
        // The interest of a prospect does not wait until tomorrow
        val c = tracker.track(AgentName.REPLY_CLASSIFIER, accountId, llm.fast, evenOverBudget = true) {
            llm.structured<Classification>(Prompts.replyClassifierSystem(today), Prompts.replyInput(subject, trimmed), llm.fast)
        }
        val intent = ReplyIntent.entries.firstOrNull { it.name == c.intent.uppercase() } ?: ReplyIntent.OTHER
        return ReplyClassification(
            intent = intent,
            confidence = c.confidence.coerceIn(0.0, 1.0),
            followUpOn = runCatching { LocalDate.parse(c.followUpOn) }.getOrNull(),
            referral = c.referral.ifBlank { null },
            summary = c.summary,
            suggestedReply = c.suggestedReply.ifBlank { null },
        )
    }
}

/** Mots qui déclenchent l'opposition sans attendre le LLM, par prudence. */
private val hardStop = Regex("(?i)(désinscri|unsubscribe|ne plus me contacter|ne plus recevoir|merci de ne plus|retirez[- ]moi|remove me|opt[- ]out)")

/** "Stop" as a request: alone on its line, before a punctuation mark or with what to stop. Not "non-stop" nor "stop by". */
private val stopRequest = Regex("(?im)(^\\W*stop\\W*$|^\\W*stop\\s*[.,;:!]|\\bstop (?:please|svp|merci|aux? |les? |emails?|e-mails?|mails?|contacting|emailing|sending|writing)|(?:please|merci de|svp) stop\\b)")

/** Outlook and Apple Mail quote without ">": a separator line, or a header block that starts with the sender. */
private val quoteSeparator = Regex("(?i)^\\s*(?:-{2,}\\s*(?:message d'origine|original message|message transféré|forwarded message)|_{10,}\\s*$)")
private val quotedSender = Regex("(?i)^\\s*\\*?(?:de|from)\\s?:.*")
private val quotedHeader = Regex("(?i)^\\s*\\*?(?:envoyé|sent|date|à|to|objet|subject)\\s?:.*")

/** Keeps the reply itself: cuts where the signature or the quoted message starts, then at [ReplyLimits.REPLY_CHARS] characters. */
internal fun trimQuoted(body: String): String {
    val lines = body.lines()
    val end = lines.indices.firstOrNull { i ->
        val line = lines[i]
        line.startsWith(">") || line.trim() == "--" || line.contains("a écrit") || line.contains("wrote:") || quoteSeparator.containsMatchIn(line) ||
            (quotedSender.matches(line) && lines.drop(i + 1).filter { it.isNotBlank() }.take(2).any(quotedHeader::matches))
    } ?: lines.size
    return lines.take(end).joinToString("\n").trimEnd().take(ReplyLimits.REPLY_CHARS)
}

/** True when the start of the reply holds an unambiguous request to stop. */
internal fun isHardStop(trimmed: String): Boolean =
    trimmed.take(ReplyLimits.HARD_STOP_SCAN_CHARS).let { hardStop.containsMatchIn(it) || stopRequest.containsMatchIn(it) }
