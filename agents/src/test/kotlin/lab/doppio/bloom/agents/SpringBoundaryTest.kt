package lab.doppio.bloom.agents

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The other modules cannot see Spring at all: it is an implementation dependency of this one. */
class SpringBoundaryTest {
    private val libraries = Regex("""\b(org\.springframework|com\.anthropic|com\.openai|okhttp3)\.""")

    @Test
    fun `un seul fichier connaît Spring AI et les bibliothèques des fournisseurs`() {
        val files = File("src").walk().filter { it.extension == "kt" && libraries.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(listOf("SpringModelClient.kt"), files)
    }
}
