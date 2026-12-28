package lab.doppio.bloom.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LinkedinProfileTest {
    @Test
    fun `une adresse https sur linkedin,com ou un de ses sous-domaines est gardée`() {
        for (good in listOf(
            "https://www.linkedin.com/in/jane-doe/", "https://linkedin.com/in/jane", "https://fr.linkedin.com/in/jane?locale=fr_FR",
            "https://WWW.LinkedIn.com/in/jane", "https://www.linkedin.com/in/jérôme-martin", "https://www.linkedin.com/in/j%C3%A9r%C3%B4me",
        )) assertEquals(good, LinkedinProfile.normalize("  $good "), good)
        assertEquals("https://www.linkedin.com/in/Jane", LinkedinProfile.normalize("HTTPS://www.linkedin.com/in/Jane"))
    }

    @Test
    fun `toute autre adresse est refusée, même quand elle contient linkedin,com`() {
        for (bad in listOf(
            "http://www.linkedin.com/in/jane", "www.linkedin.com/in/jane", "jane doe", "javascript:alert(1)//linkedin.com",
            "https://linkedin.com.evil.test/in/jane", "https://notlinkedin.com/in/jane", "https://evil.test/linkedin.com/in/jane",
            "https://evil.test/?u=https://www.linkedin.com/in/jane", "https://evil.test#.linkedin.com", "https://www.linkedin.com@evil.test/in/jane",
            "https://evil.test@www.linkedin.com/in/jane", "https://www.linkedin.com\\@evil.test", "https://", "https://www.linkedin.com/in/jane doe",
        )) {
            assertNull(LinkedinProfile.normalize(bad), bad)
            assertEquals(LinkedinProfile.INVALID, assertFailsWith<IllegalArgumentException>(bad) { LinkedinProfile.orNull(bad) }.message)
        }
    }

    @Test
    fun `rien de saisi n'est pas une erreur`() {
        for (blank in listOf(null, "", "   ")) assertNull(LinkedinProfile.orNull(blank))
    }
}
