package lab.doppio.bloom.core.guard

/**
 * What the code spots by keyword in the text of a demand, so the owner reads it next to the reply whatever the
 * model reported: a technology Doppio does not practise, a buyer who wants a freelance, a text about replies
 * written by AI. Keywords only, so each line says "cite" or "parle de", never more.
 */
object DemandTraps {
    // \b does not see accented letters: these do
    private const val START = """(?<![\p{L}])"""
    private const val END = """(?![\p{L}])"""
    private const val AI = """(?<![\p{L}])(?:ia|chatgpt|gpt|intelligence artificielle)(?![\p{L}])"""

    private val traps = listOf(
        Regex("""\bflutter\b""") to GuardMessages.TRAP_FLUTTER,
        Regex("""\breact[\s-]?native\b""") to GuardMessages.TRAP_REACT_NATIVE,
        Regex("""\bflutterflow\b|\bbubble\b|\bno[\s-]?code\b|\blow[\s-]?code\b|\badalo\b|\bglide\b""") to GuardMessages.TRAP_NO_CODE,
        Regex(
            """cherch\w*\s+(?:un|une|des)\s+(?:[\p{L}/-]+\s+){0,3}freelances?\b|pas d['’ ]\s*agences?\b|""" +
                """agences?\s+s['’ ]abstenir|freelances?\s+(?:uniquement|seulement|exclusivement)""",
        ) to GuardMessages.TRAP_FREELANCE,
        Regex(
            // A reply written by AI, a refusal of AI to answer, or a copy-paste. Whole words only: "messagerie" and
            // "une IA intégrée" describe the product, not the replies the buyer wants.
            """$START(?:réponses?|messages?|propositions?|offres?|candidatures?)$END[^.!?\n]{0,60}$START(?:générée?s?|rédigée?s?|écrite?s?|faite?s?)$END""" +
                """[^.!?\n]{0,20}$START(?:par|avec|via)$END[^.!?\n]{0,25}$AI|""" +
                """$START(?:ne pas|n['’]utilisez pas|pas d['’]|sans)$END[^.!?\n]{0,30}$AI[^.!?\n]{0,30}$START(?:répondre|réponses?|candidater|postuler|propositions?)$END|""" +
                """${START}copi(?:er|[ée]e?s?)[\s-]coll(?:er|[ée]e?s?)$END""",
        ) to GuardMessages.TRAP_AI_REPLIES,
    )

    /** The cautions found in [requestText], in a fixed order, each at most once. */
    fun detect(requestText: String): List<String> {
        val lower = requestText.lowercase()
        return traps.filter { (regex, _) -> regex.containsMatchIn(lower) }.map { it.second }
    }
}
