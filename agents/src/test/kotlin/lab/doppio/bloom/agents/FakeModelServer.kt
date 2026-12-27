package lab.doppio.bloom.agents

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A model server on this machine only: answers in this order (the last one repeats) and keeps every request.
 * [status]: the HTTP status of the answer to a given request.
 */
class FakeModelServer(private vararg val answers: String, private val status: (JsonObject) -> Int = { 200 }) : AutoCloseable {
    class Request(val path: String, val headers: Map<String, String>, val body: JsonObject)

    val requests = CopyOnWriteArrayList<Request>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.createContext("/") { exchange ->
            exchange.use {
                val body = Json.parseToJsonElement(it.requestBody.readBytes().decodeToString()).jsonObject
                requests += Request(it.requestURI.path, it.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString() }, body)
                val answer = answers[minOf(requests.size, answers.size) - 1].encodeToByteArray()
                it.responseHeaders.add("Content-Type", "application/json")
                it.sendResponseHeaders(status(body), answer.size.toLong())
                it.responseBody.write(answer)
            }
        }
        server.start()
    }

    override fun close() = server.stop(0)
}

/** The answers of each provider, in its own JSON. */
object ProviderAnswers {
    fun text(provider: LlmProvider, text: String): String = when (provider) {
        LlmProvider.ANTHROPIC -> anthropic("""{"type":"text","text":"$text"}""", "end_turn")
        LlmProvider.OLLAMA -> ollama(""""content":"$text"""")
        LlmProvider.OPENAI -> openAi(""""content":"$text"""", "stop")
    }

    /** One tool call; the models that show their reasoning show some. */
    fun readPage(provider: LlmProvider, url: String): String = when (provider) {
        LlmProvider.ANTHROPIC -> anthropic(
            """{"type":"thinking","thinking":"Je réfléchis","signature":"signature-1"},{"type":"tool_use","id":"toolu_1","name":"readPage","input":{"url":"$url"}}""", "tool_use",
        )
        LlmProvider.OLLAMA -> ollama(""""content":"","thinking":"Je réfléchis","tool_calls":[{"function":{"name":"readPage","arguments":{"url":"$url"}}}]""")
        LlmProvider.OPENAI -> openAi(""""content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"readPage","arguments":"{\"url\":\"$url\"}"}}]""", "tool_calls")
    }

    private fun anthropic(content: String, stop: String) =
        """{"id":"msg_1","type":"message","role":"assistant","model":"claude-test","content":[$content],"stop_reason":"$stop","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":5}}"""

    private fun ollama(message: String) =
        """{"model":"local-model","created_at":"2026-12-27T10:00:00Z","message":{"role":"assistant",$message},"done":true,"done_reason":"stop","prompt_eval_count":10,"eval_count":5}"""

    private fun openAi(message: String, finish: String) =
        """{"id":"c1","object":"chat.completion","created":1,"model":"gpt-test","choices":[{"index":0,"message":{"role":"assistant",$message},"finish_reason":"$finish"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}"""
}
