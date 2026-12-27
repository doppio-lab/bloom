package lab.doppio.bloom.agents

import java.io.File
import kotlin.test.fail

/**
 * Texts recorded from the library in use before the migration (src/test/resources/golden). When one differs, what was
 * really sent is written under build/golden, to compare and, for a change made on purpose, to copy over.
 */
object Golden {
    fun check(actual: Map<String, String>) {
        val different = actual.filter { (name, text) -> javaClass.getResource("/golden/$name")?.readText() != text }
        different.forEach { (name, text) -> File("build/golden/$name").apply { parentFile.mkdirs() }.writeText(text) }
        if (different.isNotEmpty()) fail("Differ from src/test/resources/golden (see build/golden): ${different.keys.joinToString()}")
    }
}
