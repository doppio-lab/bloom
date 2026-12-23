package lab.doppio.bloom.core.discovery

import lab.doppio.bloom.core.port.WebLink

/**
 * Which pages of a company site are worth reading first: careers (open roles, stack asked for), then the tech blog.
 * Judged on the subdomain, the path and the label of a link, never on the domain name itself.
 */
object SiteLinks {
    private val careers = Regex("""carri[eè]re|career|recrut|\bjobs?\b|emploi|rejoindre|rejoignez|join-?us|hiring|talents?\b""", RegexOption.IGNORE_CASE)
    private val blog = Regex("""\bblog\b|\btech\b|engineering|\bdev(?:elopers?)?\b""", RegexOption.IGNORE_CASE)

    private const val CAREERS = 0
    private const val BLOG = 1
    private const val OTHER = 2

    /** [links] with the useful ones first, in their order on the page otherwise, cut to [max]. */
    fun ranked(links: List<WebLink>, max: Int): List<WebLink> = links.sortedBy { rank(it.url, it.label) }.take(max)

    /** The careers and blog pages among [urls], shortest address first: the section comes before its articles. */
    fun sections(urls: List<String>, max: Int): List<String> =
        urls.filter { rank(it) < OTHER }.sortedWith(compareBy({ rank(it) }, { it.length })).take(max)

    private fun rank(url: String, label: String = ""): Int {
        val address = url.substringAfter("://")
        val subdomain = address.substringBefore('/').split('.').dropLast(2).joinToString(" ")
        val text = "$subdomain /${address.substringAfter('/', "")} $label"
        return when {
            careers.containsMatchIn(text) -> CAREERS
            blog.containsMatchIn(text) -> BLOG
            else -> OTHER
        }
    }
}
