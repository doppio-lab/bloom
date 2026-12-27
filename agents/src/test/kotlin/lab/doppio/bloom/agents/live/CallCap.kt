package lab.doppio.bloom.agents.live

import lab.doppio.bloom.agents.ModelClient
import lab.doppio.bloom.agents.ModelId
import lab.doppio.bloom.agents.ModelReply
import lab.doppio.bloom.agents.ModelRequest

/**
 * Bounds what a paid test can spend: at most [total] calls, and only inside a [phase] that still has some left. A call
 * that fails counts, and is the last one. What is refused never reaches [client].
 */
class CallCap(private val client: ModelClient, private val total: Int) : ModelClient {
    /** @param reply null when the call failed. */
    class Made(val model: ModelId, val reply: ModelReply?)

    val made = mutableListOf<Made>()
    private var allowed = 0

    suspend fun <T> phase(calls: Int, block: suspend () -> T): T {
        allowed = minOf(made.size + calls, total)
        try {
            return block()
        } finally {
            allowed = 0
        }
    }

    override suspend fun call(request: ModelRequest): ModelReply {
        if (made.any { it.reply == null }) throw CallRefused("A call has failed: no other one is made")
        if (made.size >= allowed) throw CallRefused("Limit reached after ${made.size} calls, $total at most")
        var reply: ModelReply? = null
        try {
            return client.call(request).also { reply = it }
        } finally {
            made += Made(request.model, reply)
        }
    }
}

class CallRefused(message: String) : IllegalStateException(message)
