package lab.doppio.bloom.core.guard

import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.Brand
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.model.Sector
import lab.doppio.bloom.core.references.Reference
import lab.doppio.bloom.core.references.ReferenceLibrary

/**
 * Garde-fou déterministe appliqué à chaque brouillon avant qu'il n'arrive dans la file de validation.
 *
 * C'est l'équivalent du claims-check du projet marketing : un message qui affirme quelque chose
 * sur le prospect sans fait sourcé, ou qui invente un chiffre, est bloqué. Le LLM rédige,
 * le code vérifie.
 */
@Serializable
enum class Severity { BLOCK, WARN }

@Serializable
data class Violation(val rule: String, val severity: Severity, val detail: String) {
    override fun toString(): String = "[$severity] $rule : $detail"
}

data class GuardInput(
    val channel: Channel,
    val stepIndex: Int,
    val subject: String?,
    val body: String,
    val citedFactIds: List<String>,
    val availableFacts: List<Fact>,
    val referenceKey: String?,
    val sector: Sector,
    val offer: Offer,
    val language: String,
)

object MessageGuard {

    /** Marqueur de citation que l'agent place dans le texte, retiré avant envoi. */
    val citationRegex = Regex("""\[F:([A-Za-z0-9_-]+)]""")

    internal val bannedFr = listOf(
        "accompagn", "digitalisation", "synergie", "partenaire de votre transformation", "leader",
        "incontournable", "expert reconnu", "n'hésitez pas", "je me permets", "solution innovante",
        "booster", "révolution", "à la pointe", "clé en main", "valeur ajoutée", "j'espère que vous allez bien",
    )
    private val bannedEn = listOf(
        "leverage", "synergy", "cutting-edge", "game-changer", "game changer", "hope this email finds you",
        "quick question", "touch base", "world-class", "best-in-class", "revolutionize", "just following up",
    )
    internal val emojiRegex = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{1F000}-\\x{1F2FF}]")
    internal val urlRegex = Regex("""https?://\S+|www\.\S+""")
    // Thousands separators: space, no-break space, narrow no-break space (French), dot, comma
    private const val NUMBER_SEPARATORS = "[ \u00A0\u202F.,]"
    internal val numberRegex = Regex("\\d+(?:$NUMBER_SEPARATORS\\d+)*")

    internal val ambiguousNames = setOf("routine", "proton")

    internal val digitRun = Regex("""\d+""")

    /**
     * Numbers written as a single word, checked like digits. Left out on purpose: the words for the always
     * allowed numbers, "neuf" and "cent" (too often not a count), and compounds such as "quatre-vingt-dix".
     */
    internal val numberWords = mapOf(
        "quatre" to "4", "cinq" to "5", "six" to "6", "sept" to "7", "huit" to "8", "dix" to "10", "onze" to "11",
        "douze" to "12", "treize" to "13", "quatorze" to "14", "seize" to "16", "quarante" to "40",
        "cinquante" to "50", "soixante" to "60",
        "four" to "4", "five" to "5", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
        "eleven" to "11", "twelve" to "12",
    )
    internal val numberWordRegex = Regex("""(?<![\p{L}-])(?:${numberWords.keys.joinToString("|")})(?![\p{L}-])""")

    /** Marker plus the space before it: "paiement [F:a2]." gives "paiement.", and "minutes ? [F:a2]" keeps its French space. */
    private val citationWithSpaceRegex = Regex(" ?" + citationRegex.pattern)

    fun stripCitations(text: String): String =
        citationWithSpaceRegex.replace(text, "").replace(Regex(" {2,}"), " ").trim()

    fun check(input: GuardInput): List<Violation> {
        val v = mutableListOf<Violation>()
        val plain = stripCitations(input.body)
        // Subject and body together: a number or a link in the subject reaches the prospect just the same
        val full = input.subject.orEmpty() + "\n" + plain
        val lower = full.lowercase()

        // Judged once the citations are gone: they never reach the prospect
        if (plain.isBlank()) v += Violation("message-vide", Severity.BLOCK, GuardMessages.EMPTY_BODY)

        // 1. Typographie et ton
        if ('—' in lower || " – " in lower) {
            v += Violation("tiret-cadratin", Severity.BLOCK, GuardMessages.EM_DASH)
        }
        if (emojiRegex.containsMatchIn(lower)) v += Violation("emoji", Severity.BLOCK, GuardMessages.EMOJI)
        val banned = if (input.language == "en") bannedEn else bannedFr
        banned.filter { it in lower }.forEach { v += Violation("vocabulaire", Severity.BLOCK, GuardMessages.bannedPhrase(it)) }
        if (plain.count { it == '!' } > 0) v += Violation("exclamation", Severity.WARN, GuardMessages.EXCLAMATION)

        // 2. Longueur par canal et par étape
        val words = plain.split(Regex("\\s+")).count { it.isNotBlank() }
        when (input.channel) {
            Channel.EMAIL -> {
                val max = if (input.stepIndex == 0) GuardLimits.FIRST_EMAIL_WORDS else GuardLimits.FOLLOW_UP_WORDS
                if (words > max) v += Violation("longueur", Severity.BLOCK, GuardMessages.emailTooLong(words, max))
                val subjectWords = input.subject?.split(" ")?.count { it.isNotBlank() } ?: 0
                if (input.subject.isNullOrBlank()) v += Violation("objet", Severity.BLOCK, GuardMessages.SUBJECT_MISSING)
                if (subjectWords > GuardLimits.SUBJECT_WARN_ABOVE) {
                    v += Violation("objet", Severity.WARN, GuardMessages.subjectTooLong(subjectWords, GuardLimits.SUBJECT_MIN_WORDS, GuardLimits.SUBJECT_MAX_WORDS))
                }
                if (input.subject?.trim()?.lowercase()?.startsWith("re:") == true) {
                    v += Violation("objet", Severity.BLOCK, GuardMessages.FAKE_REPLY_PREFIX)
                }
            }
            Channel.LINKEDIN -> if (plain.length > GuardLimits.LINKEDIN_CHARS) {
                v += Violation("longueur", Severity.BLOCK, GuardMessages.linkedinTooLong(plain.length, GuardLimits.LINKEDIN_CHARS))
            }
            Channel.PHONE -> {}
        }

        // 3. Preuves : chaque citation doit exister, le premier message doit en avoir au moins une
        val factsById = input.availableFacts.associateBy { it.id }
        val markers = citationRegex.findAll(input.body).map { it.groupValues[1] }.toSet()
        val cited = markers + input.citedFactIds
        cited.filter { it !in factsById }.forEach {
            v += Violation("fait-inconnu", Severity.BLOCK, GuardMessages.unknownCitation(it))
        }
        if (input.stepIndex == 0 && input.channel == Channel.EMAIL && markers.isEmpty()) {
            v += Violation("sans-preuve", Severity.BLOCK, GuardMessages.NO_EVIDENCE)
        }

        // 4. Chiffres inventés : tout nombre doit figurer dans un fait cité ou dans la preuve de la référence
        val reference = input.referenceKey?.let { ReferenceLibrary.byKey(it) }
        val provenanceText = buildString {
            cited.mapNotNull { factsById[it] }.forEach {
                // The statement of a web page fact holds a sentence written by the model: only the quote was checked
                if (it.kind != FactKind.WEB_PAGE || it.excerpt == null) append(it.statement).append(' ')
                append(it.excerpt.orEmpty()).append(' ')
            }
            reference?.let { append(it.proof) }
            append(' ').append(input.offer.label)
        }
        val known = knownNumbers(provenanceText)
        writtenNumbers(full)
            .filter { it !in GuardLimits.ALWAYS_ALLOWED_NUMBERS && it !in known }
            .forEach { v += Violation("chiffre-non-sourcé", Severity.BLOCK, GuardMessages.unsourcedNumber(it)) }

        // 5. Références clients : seulement celles qui ont une raison d'être citées
        if (reference == null && input.referenceKey != null) {
            v += Violation("référence", Severity.BLOCK, GuardMessages.unknownReference(input.referenceKey))
        }
        if (reference != null && !ReferenceLibrary.isAllowed(reference.key, input.sector, input.offer)) {
            v += Violation("référence", Severity.BLOCK, GuardMessages.irrelevantReference(reference.client))
        }
        undeclaredClients(lower, input.referenceKey).forEach {
            // "Routine" est aussi un mot courant : on alerte sans bloquer.
            val severity = if (it.key in ambiguousNames) Severity.WARN else Severity.BLOCK
            v += Violation("référence", severity, GuardMessages.undeclaredReference(it.client))
        }
        if (reference != null && !reference.detailsPublic && reference.proof.lowercase() in lower) {
            v += Violation("référence", Severity.WARN, GuardMessages.uncitableReferenceDetail(reference.client))
        }

        // 6. Délivrabilité
        if (input.channel == Channel.EMAIL && input.stepIndex == 0 && urlRegex.containsMatchIn(full)) {
            v += Violation("lien", Severity.BLOCK, GuardMessages.NO_LINK_IN_FIRST_EMAIL)
        }
        urlRegex.findAll(full).map { it.value }.filterNot(::isOwnLink).forEach {
            v += Violation("lien", Severity.BLOCK, GuardMessages.externalLink(it))
        }

        // 7. Un message, une question
        if (input.channel == Channel.EMAIL && plain.count { it == '?' } == 0) {
            v += Violation("appel-à-l'action", Severity.WARN, GuardMessages.NO_QUESTION)
        }
        if (plain.count { it == '?' } > GuardLimits.MAX_QUESTIONS) {
            v += Violation("appel-à-l'action", Severity.WARN, GuardMessages.TOO_MANY_QUESTIONS)
        }
        return v
    }

    /** True for the site of [Brand.DOMAIN] itself: "doppio.example.com" or "example.com/?u=doppio..." only look like it. */
    internal fun isOwnLink(url: String): Boolean {
        val authority = url.lowercase().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').trimEnd('.', ',', ';', '!', ')')
        return host == Brand.DOMAIN || host.endsWith("." + Brand.DOMAIN)
    }

    fun isPublishable(violations: List<Violation>): Boolean = violations.none { it.severity == Severity.BLOCK }

    /**
     * Numbers a text vouches for. Whole numbers only: "40" is not sourced by a text that says "1405". A number is
     * known as written ("5.2" as 52), as each of its digit runs (5 and 2), and without leading zeros (05 as 5).
     */
    internal fun knownNumbers(provenance: String): Set<String> =
        (digitRun.findAll(provenance.normalizeNumbers()) + digitRun.findAll(provenance))
            .flatMap { sequenceOf(it.value, it.value.trimStart('0')) }.toSet()

    /** Numbers a message states, in digits or as a single word, each once. */
    internal fun writtenNumbers(plain: String): List<String> =
        (numberRegex.findAll(plain).map { it.value.normalizeNumber() } +
            numberWordRegex.findAll(plain.lowercase()).map { numberWords.getValue(it.value) }).distinct().toList()

    /** Clients of the library named in [lower] (lowercase text) other than the declared reference. */
    internal fun undeclaredClients(lower: String, declaredKey: String?): List<Reference> =
        ReferenceLibrary.all
            .filter { it.key != declaredKey }
            .filter { ref -> ref.client.substringBefore(" (").lowercase().let { name -> Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(lower) } }

    internal fun String.normalizeNumber(): String = replace(Regex(NUMBER_SEPARATORS), "")
    private fun String.normalizeNumbers(): String = numberRegex.replace(this) { it.value.normalizeNumber() }
}
