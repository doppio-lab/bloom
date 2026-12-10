package lab.doppio.bloom.core.port

/** An app found on a store by a search. */
data class AppFound(
    val name: String,
    val seller: String?,
    val rating: Double?,
    val ratingCount: Long?,
    val url: String,
    val description: String = "",
)

/** Searches a public app store for the apps that answer a need. */
interface AppSearch {
    suspend fun search(term: String, limit: Int): List<AppFound>
}

data class WebResult(val title: String, val url: String, val snippet: String)

/** A web search engine. Optional: bound only when a key is configured. */
interface WebSearch {
    suspend fun search(query: String, limit: Int): List<WebResult>
}

data class CitedPage(val title: String, val text: String)

/**
 * Reads a public page that a request cites. The address comes from a stranger: the implementation must refuse
 * anything that is not a public https page, and never follow a redirect.
 */
interface CitedPages {
    suspend fun read(url: String, maxChars: Int): CitedPage?
}
