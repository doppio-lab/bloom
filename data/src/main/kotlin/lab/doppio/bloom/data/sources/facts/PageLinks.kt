package lab.doppio.bloom.data.sources.facts

import lab.doppio.bloom.core.port.WebLink
import org.jsoup.nodes.Document

private const val LINK_LABEL_CHARS = 80

/** The web addresses the page at [pageUrl] links to, each once, without the page itself. */
internal fun Document.webLinks(pageUrl: String): List<WebLink> = select("a[href]").mapNotNull { a ->
    val url = a.absUrl("href").substringBefore('#')
    if (!url.startsWith("https://") && !url.startsWith("http://") || url == pageUrl) return@mapNotNull null
    WebLink(a.text().ifBlank { a.attr("aria-label") }.trim().take(LINK_LABEL_CHARS), url)
}.distinctBy { it.url }
