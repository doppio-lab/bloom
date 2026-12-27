package lab.doppio.bloom.agents.live

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** On the real Ollama: about 45 minutes. Only `./gradlew :agents:compareEngines` runs it, once nothing else uses the model. */
@Tag("ollama")
class EngineComparisonTest {
    @Test
    fun `Spring fait aussi bien que Koog sur le modèle local`() = runBlocking {
        val passed = EngineComparison("http://localhost:11434", "qwen3.6:35b", File("build/reports/engine-comparison.md")).run()
        assertEquals(emptyList(), passed, "see agents/build/reports/engine-comparison.md")
    }
}
