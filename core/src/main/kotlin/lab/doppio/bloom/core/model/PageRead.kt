package lab.doppio.bloom.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What became of a page Bloom asked a company site for. */
enum class PageReadResult {
    /** Enough text to look for quotes in. */
    READ,

    /** The site answered with an error status: missing page, robot turned away, breakdown. */
    REFUSED,

    /** Nothing usable came back: no answer, a type Bloom does not read, a redirect it does not follow. */
    UNREADABLE,

    /** The page came back with less than [PageRead.NEARLY_EMPTY_CHARS] characters of text once cleaned. */
    NEARLY_EMPTY,
}

/**
 * A page asked for, as the journal keeps it (PAGE_READ). [url] is the address asked for, not the one a redirect led to.
 * [charsBefore] and [charsAfter] are the length of its text before and after the menus and the footer are removed:
 * a nearly empty page that was already so before the cleaning most likely builds its text with JavaScript.
 * So does one with [emptyMain]: its menus had text, but the area meant for its content had none. Only set when true.
 */
@Serializable
data class PageRead(val url: String, val result: PageReadResult, val status: Int? = null, val charsBefore: Int? = null, val charsAfter: Int? = null, val emptyMain: Boolean = false) {
    fun toJson(): String = Json.encodeToString(serializer(), this)

    companion object {
        /** Below this, a page holds a title and a cookie notice at best. scripts/page-reads.sql uses the same number. */
        const val NEARLY_EMPTY_CHARS = 200
        private const val FIRST_ERROR_STATUS = 400

        /**
         * Judges a page from what came back. No [charsAfter] means no text could be read at all. [mainChars] is the text
         * of its main area before the cleaning, null when the page does not mark one.
         */
        fun of(url: String, status: Int?, charsBefore: Int? = null, charsAfter: Int? = null, mainChars: Int? = null): PageRead {
            val result = when {
                status != null && status >= FIRST_ERROR_STATUS -> PageReadResult.REFUSED
                charsAfter == null -> PageReadResult.UNREADABLE
                charsAfter < NEARLY_EMPTY_CHARS -> PageReadResult.NEARLY_EMPTY
                else -> PageReadResult.READ
            }
            val emptyMain = result == PageReadResult.NEARLY_EMPTY && mainChars != null && mainChars < NEARLY_EMPTY_CHARS
            // The query string and the fragment can carry an email or a token, and the count does not need them
            return PageRead(url.substringBefore('#').substringBefore('?'), result, status, charsBefore, charsAfter, emptyMain)
        }
    }
}
