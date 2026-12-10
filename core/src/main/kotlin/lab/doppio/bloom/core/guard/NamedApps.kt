package lab.doppio.bloom.core.guard

/**
 * The apps the research found that a reply names, and whether it speaks against one. An app is recognised by the
 * first word of its store name or of its publisher ("Eversports" or "Eversport" for « EVERSPORTS Réserver sport »
 * (Eversport GmbH)), so a short or common first word is ignored. What a reply may say of a third party is what its
 * listing says: a sentence that names an app and carries a word of criticism is refused, whatever its intent.
 */
object NamedApps {
    /** A finding summary as the research writes it: « name » (publisher) : rating. */
    private val listing = Regex("""«\s*(.+?)\s*»(?:\s*\(([^)]+)\))?""")
    private val words = Regex("""[^\p{L}\p{N}]+""")
    private val sentence = Regex("""[^.!?\n]+""")

    /** Shorter than this, a first word is too common to mean the app. */
    private const val MIN_BRAND_CHARS = 5

    private val critical = listOf(
        "contrairement", "générique", "impose", "ralenti", "ne permet", "ne sait pas", "ne gère", "ne propose pas", "n'offre pas",
        "limité", "limite", "manque", "incapable", "lourd", "défaut", "moins bien", "inadapté", "pas adapté", "dépassé", "standardisé", "rigide",
    )

    private data class App(val name: String, val brands: List<Regex>) {
        /** Named as a proper noun: "Padel Now" is named by "Padel", not by a sentence about padel. */
        fun namedIn(text: String): Boolean = brands.any { brand -> brand.findAll(text).any { it.value.first().isUpperCase() } }
    }

    private fun apps(summaries: List<String>): List<App> = summaries.mapNotNull { listing.find(it) }.map { m ->
        val brands = listOf(m.groupValues[1], m.groupValues[2]).mapNotNull { text -> text.split(words).firstOrNull { it.isNotEmpty() } }
            .filter { it.length >= MIN_BRAND_CHARS }.distinctBy { it.lowercase() }
            .map { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
        App(m.groupValues[1], brands)
    }.filter { it.brands.isNotEmpty() }.distinctBy { it.name }

    /** Store names of the apps that [body] names. */
    fun named(body: String, appSummaries: List<String>): List<String> =
        apps(appSummaries).filter { it.namedIn(body) }.map { it.name }

    /** Store names of the apps that a sentence of [body] names together with a word of criticism. */
    fun criticised(body: String, appSummaries: List<String>): List<String> {
        val sentences = sentence.findAll(body).map { it.value }.toList()
        return apps(appSummaries).filter { app ->
            sentences.any { s -> app.namedIn(s) && critical.any { it in s.lowercase() } }
        }.map { it.name }
    }
}
