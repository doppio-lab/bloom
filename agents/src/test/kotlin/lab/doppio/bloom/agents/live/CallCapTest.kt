package lab.doppio.bloom.agents.live

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.agents.ModelHttpException
import lab.doppio.bloom.agents.ModelReply
import lab.doppio.bloom.agents.ModelRequest
import lab.doppio.bloom.agents.StopReason
import lab.doppio.bloom.agents.Turn
import lab.doppio.bloom.agents.testModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The only thing between a mistake and an invoice. */
class CallCapTest {
    private var sent = 0
    private val request = ModelRequest(testModel, listOf(Turn.User("Question")))
    private val cap = CallCap({ sent++; ModelReply(Turn.Assistant("Fini"), StopReason.END, 10, 5) }, total = 14)

    @Test
    fun `le quinzième appel ne part pas, même si la phase en permettait plus`() = runTest {
        cap.phase(20) {
            repeat(14) { cap.call(request) }
            assertFailsWith<CallRefused> { cap.call(request) }
        }
        cap.phase(1) { assertFailsWith<CallRefused> { cap.call(request) } }
        assertEquals(14, sent)
    }

    @Test
    fun `une phase d'un appel refuse le deuxième, et la suivante repart avec les siens`() = runTest {
        cap.phase(1) {
            cap.call(request)
            assertFailsWith<CallRefused> { cap.call(request) }
        }
        cap.phase(2) { repeat(2) { cap.call(request) } }
        assertEquals(3, sent)
    }

    @Test
    fun `hors d'une phase, aucun appel ne part`() = runTest {
        assertFailsWith<CallRefused> { cap.call(request) }
        cap.phase(5) { cap.call(request) }
        assertFailsWith<CallRefused> { cap.call(request) }
        assertEquals(1, sent)
    }

    @Test
    fun `un appel en échec compte, et plus aucun ne part`() = runTest {
        var tried = 0
        val failing = CallCap({ tried++; throw ModelHttpException(500, "anthropic") }, total = 14)
        failing.phase(9) {
            assertFailsWith<ModelHttpException> { failing.call(request) }
            assertFailsWith<CallRefused> { failing.call(request) }
        }
        failing.phase(1) { assertFailsWith<CallRefused> { failing.call(request) } }
        assertEquals(1, tried)
        assertNull(failing.made.single().reply)
    }
}
