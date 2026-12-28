package lab.doppio.bloom.core.guard

import lab.doppio.bloom.core.Brand
import lab.doppio.bloom.core.model.DemandReplyLimits
import lab.doppio.bloom.core.references.ReferenceLibrary

/**
 * What the guard needs to judge a reply. [requestText] is everything the client wrote, title and budget included:
 * a number or a client name found there may be repeated in the reply.
 */
data class DemandReplyGuardInput(
    val body: String,
    val requestText: String,
    val referenceKey: String?,
    /** The summaries of what the research found: a rating or a count read there may be repeated, a price or a deadline may not. */
    val researchText: String = "",
    /** The summaries of the apps the research found: a reply may name one, never speak against it. */
    val appSummaries: List<String> = emptyList(),
)

/**
 * Deterministic check of a reply prepared for a marketplace demand, before the owner copies it. Same idea as
 * [MessageGuard], without what only an email sequence has (subject, step, cited facts): the model writes, the
 * code checks. The reply is pasted on the platform by a person, so it carries no link and no contact detail.
 */
object DemandReplyGuard {
    private val superlatives = listOf(
        "le meilleur", "la meilleure", "les meilleurs", "les meilleures", "inégalé", "inégalable", "imbattable",
        "numéro un", "n°1", "sans équivalent",
    )
    private val emailRegex = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")
    private val phoneRegex = Regex("""(?<!\d)(?:(?:\+|00)33[\s.-]?(?:\(0\)[\s.-]?)?|0)[1-9](?:[\s.-]?\d{2}){4}(?!\d)""")

    /** A link written without its protocol ("linkedin.com/in/x"). A bare "asp.net" or "node.js" is a technology, not a link. */
    private val bareLink = Regex("""\b[\w-]+\.(?:com|fr|io|net|org|co|app|dev|eu|me)/\S+""")

    /** Our own site, whatever the extension. */
    private val ownSite = Regex("""\b${Regex.escape(Brand.DOMAIN.substringBeforeLast('.'))}\.\p{L}{2,}""")
    private val messaging = Regex("""\b(?:whatsapp|telegram|skype)\b""")

    /** Spaces a model writes inside "3 000 €" or a phone number, read as plain spaces. */
    private val thinSpaces = Regex("[\u00A0\u202F\u2007\u2009]")

    private const val UNITS = """k?\s?€|k?\s?euros?|eur\b|jours?|jrs?\b|j\b|semaines?|sem\b\.?|mois|heures?|h\b"""
    private const val NOT_A_LETTER = """(?![\p{L}])"""
    private val pricedDigits = Regex("""(${MessageGuard.numberRegex.pattern})\s*($UNITS)$NOT_A_LETTER""")
    private val pricedWordList = listOf("deux", "trois", "quinze", "vingt", "trente", "cent", "cents", "mille") + MessageGuard.numberWords.keys
    private val pricedWords = Regex("""(?<![\p{L}-])(?:${pricedWordList.joinToString("|")})\s+(?:$UNITS)$NOT_A_LETTER""")

    /** "un" and "une" are articles first: they only count before a duration that follows a deadline preposition. */
    private val pricedArticles = Regex("""(?<![\p{L}])(?:en|sous|dans|d['’]ici)\s+une?\s+(?:jours?|semaines?|mois|heures?)$NOT_A_LETTER""")

    fun check(input: DemandReplyGuardInput): List<Violation> {
        val v = mutableListOf<Violation>()
        val plain = input.body.replace(thinSpaces, " ").trim()
        val lower = plain.lowercase()
        val request = input.requestText.replace(thinSpaces, " ")
        val requestLower = request.lowercase()

        if (plain.isBlank()) v += Violation("message-vide", Severity.BLOCK, GuardMessages.EMPTY_BODY)

        // 1. Typography and tone
        if ('\u2014' in lower || " – " in lower) v += Violation("tiret-cadratin", Severity.BLOCK, GuardMessages.EM_DASH)
        if (MessageGuard.emojiRegex.containsMatchIn(lower)) v += Violation("emoji", Severity.BLOCK, GuardMessages.EMOJI)
        MessageGuard.bannedFr.filter { it in lower }.forEach { v += Violation("vocabulaire", Severity.BLOCK, GuardMessages.bannedPhrase(it)) }
        superlatives.filter { it in lower }.forEach { v += Violation("superlatif", Severity.BLOCK, GuardMessages.superlative(it)) }
        if ('!' in plain) v += Violation("exclamation", Severity.WARN, GuardMessages.EXCLAMATION)

        // 2. Length
        val words = plain.split(Regex("\\s+")).count { it.isNotBlank() }
        if (words > DemandReplyLimits.REPLY_MAX_WORDS) {
            v += Violation("longueur", Severity.BLOCK, GuardMessages.replyTooLong(words, DemandReplyLimits.REPLY_MAX_WORDS))
        }

        // 3. No way to leave the platform: the buyer answers there
        val leavesPlatform = listOf(MessageGuard.urlRegex, emailRegex, phoneRegex).any { it.containsMatchIn(plain) } ||
            listOf(bareLink, ownSite, messaging).any { it.containsMatchIn(lower) }
        if (leavesPlatform) v += Violation("coordonnées", Severity.BLOCK, GuardMessages.NO_CONTACT_DETAILS)

        // 4. Invented numbers: a number comes from the request, from the proof of the declared reference, or from
        // the short lists of numbers always allowed
        val reference = input.referenceKey?.let { ReferenceLibrary.byKey(it) }
        val provenance = request + " " + reference?.proof.orEmpty()
        // What the research found sources whole numbers only (a rating, a number of reviews), never their pieces:
        // it is free text from strangers, and any digit of it would otherwise pass
        val known = MessageGuard.knownNumbers(provenance) + MessageGuard.writtenNumbers(provenance) +
            MessageGuard.writtenNumbers(input.researchText.replace(thinSpaces, " "))
        MessageGuard.writtenNumbers(plain)
            .filter { it !in GuardLimits.ALWAYS_ALLOWED_NUMBERS && it !in DemandReplyLimits.STUDIO_NUMBERS && it !in known }
            .forEach { v += Violation("chiffre-non-sourcé", Severity.BLOCK, GuardMessages.numberNotInRequest(it)) }

        // 5. No price and no deadline of our own, even with an everyday number: only what the client wrote, as an
        // amount or a duration. "500 €" is not the client's "1 500 €", and "3 semaines" is not sourced by "3 écrans".
        val clientAmounts = pricedDigits.findAll(requestLower).map { it.amount() }.toSet()
        val requestSqueezed = requestLower.squeezed()
        val commitments = pricedDigits.findAll(lower).filter { it.amount() !in clientAmounts } +
            (pricedWords.findAll(lower) + pricedArticles.findAll(lower)).filter { it.value.squeezed() !in requestSqueezed }
        commitments.map { it.value.squeezed() }.distinct().forEach {
            v += Violation("engagement-chiffré", Severity.BLOCK, GuardMessages.pricedCommitment(it))
        }

        // 6. Client references: one declared reference with a public case study, no other client named
        if (reference == null && input.referenceKey != null) {
            v += Violation("référence", Severity.BLOCK, GuardMessages.unknownReference(input.referenceKey))
        }
        if (reference != null && reference !in ReferenceLibrary.publicCaseStudies) {
            v += Violation("référence", Severity.BLOCK, GuardMessages.referenceWithoutPublicProof(reference.client))
        }
        // A name the client wrote may be repeated: warn, do not block. A name the research found does not get that
        // pass: one of our clients met in an app listing is still not a reference we may name
        val namedByClient = MessageGuard.undeclaredClients(requestLower, null).map { it.key }.toSet()
        MessageGuard.undeclaredClients(lower, input.referenceKey).forEach {
            // "routine" is also a common word: warn without blocking
            val severity = if (it.key in MessageGuard.ambiguousNames || it.key in namedByClient) Severity.WARN else Severity.BLOCK
            v += Violation("référence", severity, GuardMessages.undeclaredReference(it.client))
        }

        // 7. An app the research found may be named, not judged: nothing here knows more than its listing
        NamedApps.criticised(plain, input.appSummaries).forEach {
            v += Violation("application-nommée", Severity.BLOCK, GuardMessages.namedAppCriticised(it))
        }

        // 8. One reply, one question
        val questions = plain.count { it == '?' }
        if (questions == 0) v += Violation("appel-à-l'action", Severity.WARN, GuardMessages.NO_QUESTION)
        if (questions > GuardLimits.MAX_QUESTIONS) v += Violation("appel-à-l'action", Severity.WARN, GuardMessages.TOO_MANY_QUESTIONS)
        return v
    }

    private fun String.squeezed(): String = replace(Regex("\\s+"), " ").trim()

    /** A number with what it counts: euros, thousands of euros, or a unit of time, whatever the way it is abbreviated. */
    private fun MatchResult.amount(): Pair<String, String> {
        val unit = groupValues.last().trim()
        val kind = when {
            unit.startsWith("k") -> "k€"
            unit.startsWith("€") || unit.startsWith("eur") -> "€"
            unit.startsWith("j") -> "jour"
            unit.startsWith("sem") -> "semaine"
            unit.startsWith("h") -> "heure"
            else -> unit
        }
        return with(MessageGuard) { groupValues[1].normalizeNumber() } to kind
    }
}
