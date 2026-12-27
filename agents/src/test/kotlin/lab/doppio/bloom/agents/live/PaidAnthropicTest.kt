package lab.doppio.bloom.agents.live

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Calls Anthropic for real, with a key and a price: about $0.13, 14 calls at most. Started by the owner only, in their
 * own terminal, with `./gradlew :agents:paidAnthropicTest --no-daemon`.
 */
@Tag("paid")
class PaidAnthropicTest {
    @Test
    fun `les agents travaillent avec Anthropic`() = runBlocking {
        val key = assertNotNull(System.getenv("ANTHROPIC_API_KEY")?.takeIf { it.isNotBlank() }, "ANTHROPIC_API_KEY is not set")
        PaidAnthropicRun(url = null, key, File("build/reports/paid-anthropic.md")).run()
    }
}
