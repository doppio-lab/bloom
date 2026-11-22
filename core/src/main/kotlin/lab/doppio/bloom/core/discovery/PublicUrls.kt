package lab.doppio.bloom.core.discovery

/**
 * Addresses found in a text written by a stranger. Only what looks like a public https page is kept: no other
 * protocol, no credentials, no port, no IP address, no local or internal name. The network layer checks again
 * where the name resolves; this is the first filter, pure and testable.
 */
object PublicUrls {
    private val candidate = Regex("""https?://[^\s<>"'()\[\]]+""", RegexOption.IGNORE_CASE)
    private val publicHost = Regex("""(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}""")
    private val internalSuffixes = listOf(".local", ".localhost", ".internal", ".lan", ".home", ".corp", ".test", ".invalid", ".example")

    /** The public https addresses cited in [text], in order, each once, without a trailing punctuation mark. */
    fun citedIn(text: String): List<String> =
        candidate.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }.filter(::isPublicHttps).distinct().toList()

    fun isPublicHttps(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        val authority = url.substring("https://".length).substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        if ('@' in authority || ':' in authority) return false
        return publicHost.matches(authority) && internalSuffixes.none { authority.endsWith(it) }
    }

    /** The host exactly as it will be resolved. */
    fun authority(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').lowercase()

    /** The site as shown to a reader: the host without its "www.". */
    fun host(url: String): String = authority(url).removePrefix("www.")
}
