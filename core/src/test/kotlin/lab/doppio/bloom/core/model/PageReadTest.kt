package lab.doppio.bloom.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageReadTest {
    private val url = "https://acme.fr/carrieres"

    @Test
    fun `une page qui a assez de texte est lue`() {
        assertEquals(PageRead(url, PageReadResult.READ, 200, 900, 200), PageRead.of(url, 200, charsBefore = 900, charsAfter = 200))
    }

    @Test
    fun `une page de moins de 200 caractères après nettoyage est presque vide`() {
        assertEquals(PageRead(url, PageReadResult.NEARLY_EMPTY, 200, 900, 199), PageRead.of(url, 200, charsBefore = 900, charsAfter = 199))
    }

    @Test
    fun `une page presque vide dont la zone principale l'était déjà est signalée`() {
        fun emptyMain(charsAfter: Int, mainChars: Int?) = PageRead.of(url, 200, charsBefore = 1_800, charsAfter = charsAfter, mainChars = mainChars).emptyMain
        assertTrue(emptyMain(charsAfter = 0, mainChars = 0))
        assertTrue(emptyMain(charsAfter = 0, mainChars = 199))
        assertFalse(emptyMain(charsAfter = 0, mainChars = 200), "its text was there before the cleaning")
        assertFalse(emptyMain(charsAfter = 0, mainChars = null), "no main area to judge")
        assertFalse(emptyMain(charsAfter = 200, mainChars = 0), "the page has text elsewhere")
    }

    @Test
    fun `un statut d'erreur est un refus`() {
        for (status in listOf(401, 403, 404, 429, 503)) assertEquals(PageRead(url, PageReadResult.REFUSED, status), PageRead.of(url, status))
    }

    @Test
    fun `sans texte ni statut d'erreur, la page est illisible`() {
        // No answer, a type Bloom does not read, a redirect it does not follow
        for (status in listOf(null, 200, 302)) assertEquals(PageRead(url, PageReadResult.UNREADABLE, status), PageRead.of(url, status))
    }

    @Test
    fun `l'adresse est gardée sans paramètres ni ancre`() {
        for (asked in listOf("$url?email=alex@acme.fr", "$url#offres", "$url?a=1#offres", "$url#offres?a=1")) assertEquals(url, PageRead.of(asked, 403).url)
    }

    @Test
    fun `stored form`() {
        assertEquals(
            """{"url":"$url","result":"NEARLY_EMPTY","status":200,"charsBefore":40,"charsAfter":0}""",
            PageRead.of(url, 200, charsBefore = 40, charsAfter = 0).toJson(),
        )
        assertEquals("""{"url":"$url","result":"UNREADABLE"}""", PageRead.of(url, null).toJson())
        assertEquals(
            """{"url":"$url","result":"NEARLY_EMPTY","status":200,"charsBefore":1839,"charsAfter":0,"emptyMain":true}""",
            PageRead.of(url, 200, charsBefore = 1_839, charsAfter = 0, mainChars = 0).toJson(),
        )
    }
}
