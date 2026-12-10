package lab.doppio.bloom.core.model

/** What bounds a reply prepared for a marketplace demand: the guard, the prompt and the use cases read these. */
object DemandReplyLimits {
    /** A reply pasted on the platform stays short enough to be read in one go. */
    const val REPLY_MAX_WORDS = 220

    /** Below this the text of a request says too little to write from. */
    const val MIN_REQUEST_CHARS = 80

    /** A longer request is cut here before it reaches the model. */
    const val MAX_REQUEST_CHARS = 6_000

    /** Numbers of the studio description a reply may state without the request saying them ("10+ ans"). */
    val STUDIO_NUMBERS: Set<String> = setOf("10")

    /** Automatic preparation gives up on a demand after this many failed tries. */
    const val MAX_AUTO_ATTEMPTS = 3

    /** Wait after the first failed try; it doubles on every further failure. */
    const val BACKOFF_BASE_MINUTES = 60L

    /**
     * Longest reason kept when a reply could not be written, first line only: an error of the model may quote
     * what it was given, and the text of a request is never stored.
     */
    const val ERROR_CHARS = 200

    /** Replies prepared per scheduler pass when nothing else is configured. */
    const val DEFAULT_PER_TICK = 5

    /**
     * Pages read per scheduler pass, at most. A demand found closed costs a page read and no reply, so it does not
     * use up the replies of the pass: this bounds the requests instead.
     */
    const val PAGE_READS_PER_TICK = 20

    // --- Research before writing -----------------------------------------------------------------------

    /** Searches the model may ask for, per kind. */
    const val MAX_APP_QUERIES = 2
    const val MAX_WEB_QUERIES = 2

    /** A search is a few generic words, never a sentence of the request. */
    const val QUERY_CHARS = 60

    /** Results kept per search, and findings kept per kind. */
    const val RESULTS_PER_QUERY = 3
    const val FINDINGS_PER_KIND = 5

    /** Pages cited by the request that are read, and how much of each is shown to the writer. */
    const val MAX_CITED_PAGES = 2
    const val CITED_PAGE_CHARS = 1_200

    /** Longest summary of a finding, as kept with the reply and shown on the card. */
    const val SUMMARY_CHARS = 200

    /** Longest excerpt of an app description or a web result shown to the writer. */
    const val EXCERPT_CHARS = 300
}
