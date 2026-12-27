package lab.doppio.bloom.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Mechanical checks for the rules in AGENTS.md that an agent would otherwise have to remember. They read files
 * only (no server, no database) so they run with `./gradlew :app:test` in a couple of seconds.
 *
 * - Design: the interface only uses Prisme tokens. Colours live in static/prisme/tokens.css, copied from the design
 *   system; a colour literal or a font name in index.html means someone added a token the design does not have.
 * - Privacy: the page loads nothing from another host (fonts and scripts are served by Bloom).
 * - Claims: sentences that marketing/claims-audit.md marks False must not come back in the interface or the README.
 *   To add one, put its exact words in [falseClaims]. To lift one after the claim became true, delete it here.
 */
class ProjectRulesTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val indexHtml: String =
        checkNotNull(javaClass.classLoader.getResource("static/index.html")) { "static/index.html missing" }.readText()

    /** The page layer of index.html: Prisme (tokens and components) sits in its own files. */
    private val pageCss: String = Regex("(?s)<style>(.*?)</style>").find(indexHtml)!!.groupValues[1]

    @Test
    fun `index html has no colour literal, every colour is a Prisme token`() {
        val literals = Regex("#[0-9a-fA-F]{3,8}\\b|\\b(?:rgba?|hsla?|hwb|lab|lch|oklab|oklch)\\(")
            .findAll(pageCss).map { it.value }.toList()
        assertTrue(literals.isEmpty(), "Colour literals in index.html: $literals. Use a Prisme token (AGENTS.md, rule 4).")
    }

    @Test
    fun `index html loads nothing from another host`() {
        val external = Regex("<(?:link|script|img|iframe)\\b[^>]*\\b(?:href|src)=\"(?:https?:)?//[^\"]*\"|@import|url\\(\\s*['\"]?(?:https?:)?//")
            .findAll(indexHtml).map { it.value }.toList()
        assertTrue(external.isEmpty(), "External resources in index.html: $external. Serve them from static/.")
    }

    @Test
    fun `every Prisme file index html links to is served`() {
        val linked = Regex("(?:href|src)=\"(prisme/[^\"]+)\"").findAll(indexHtml).map { it.groupValues[1] }.toList()
        assertTrue(linked.isNotEmpty(), "index.html links no Prisme file")
        val missing = linked.filter { javaClass.classLoader.getResource("static/$it") == null }
        assertTrue(missing.isEmpty(), "Missing in static/: $missing")
    }

    @Test
    fun `index html only sets fonts through the font tokens`() {
        val literal = Regex("font-family\\s*:\\s*+(?!var\\()[^;}]+").findAll(pageCss).map { it.value.trim() }.toList()
        assertTrue(literal.isEmpty(), "font-family must be var(--font-sans) or var(--font-mono), found: $literal")
    }

    @Test
    fun `index html gives no bar a minimum width at zero`() {
        // A minimum written straight in a width also applies to 0: barWidth is the one place that tells the two apart
        val floored = Regex("width:\\$\\{Math\\.max\\([^}]*}").findAll(indexHtml).map { it.value }.toList()
        assertTrue(floored.isEmpty(), "Bars partly filled at 0 in index.html: $floored. Use barWidth(value, max).")
    }

    private val falseClaims = listOf(
        "chaque affirmation est reliée à un fait sourcé", // C3: the guard checks markers, not every sentence
        "pour votre équipe", // C21: Bloom is not configurable by another team
        "ne quittent jamais votre machine", // C22: SMTP, Dropcontact and the default LLM provider still see data
        "12 catégories", // C24: the code reads 21 genres
    )

    @Test
    fun `interface and README do not repeat claims the audit marks False`() {
        val texts = mapOf("index.html" to indexHtml, "README.md" to File(root, "README.md").readText())
        val found = texts.flatMap { (name, text) -> falseClaims.filter { text.contains(it, ignoreCase = true) }.map { "$name: \"$it\"" } }
        if (found.isNotEmpty()) fail("Claims marked False in marketing/claims-audit.md: $found")
    }
}
