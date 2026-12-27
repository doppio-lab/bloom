package lab.doppio.bloom.agents

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** What the server does with one request. [dropped]: it reads the request in full, then closes the connection without an answer. */
data class Answer(val body: String = "", val status: Int = 200, val delayMs: Long = 0, val dropped: Boolean = false, val headers: Map<String, String> = emptyMap())

/**
 * A model server on this machine only: answers in this order (the last one repeats) and keeps every request.
 * [status]: the HTTP status of the answer to a given request, instead of the one of the [Answer].
 */
class FakeModelServer(private val answers: List<Answer>, private val status: ((JsonObject) -> Int)? = null) : AutoCloseable {
    constructor(vararg answers: Answer) : this(answers.toList())
    constructor(vararg answers: String, status: ((JsonObject) -> Int)? = null) : this(answers.map { Answer(it) }, status)

    /** Header names are lowercase. Two requests with the same [connection] used the same one. */
    class Request(val path: String, val headers: Map<String, String>, val body: JsonObject, val connection: Int)

    val requests = CopyOnWriteArrayList<Request>()
    private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = threads
        server.createContext("/") { exchange -> exchange.use(::answer) }
        server.start()
    }

    private fun answer(exchange: HttpExchange) {
        val body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
        val headers = exchange.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString() }
        val number = synchronized(requests) {
            requests += Request(exchange.requestURI.path, headers, body, exchange.remoteAddress.port)
            requests.size
        }
        val answer = answers[minOf(number, answers.size) - 1]
        // The client may have left by then, cancelled or timed out: some tests want exactly that
        try {
            Thread.sleep(answer.delayMs)
            if (answer.dropped) return
            val bytes = answer.body.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            answer.headers.forEach(exchange.responseHeaders::add)
            exchange.sendResponseHeaders(status?.invoke(body) ?: answer.status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        } catch (_: Exception) {
        }
    }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }
}

/** The answers of each provider, in its own JSON. */
object ProviderAnswers {
    /** [cut]: the answer stopped at the token limit. */
    fun text(provider: LlmProvider, text: String, cut: Boolean = false): String = when (provider) {
        LlmProvider.ANTHROPIC -> anthropic("""{"type":"text","text":${quoted(text)}}""", if (cut) "max_tokens" else "end_turn")
        LlmProvider.OLLAMA -> ollama(""""content":${quoted(text)}""", if (cut) "length" else "stop")
        LlmProvider.OPENAI -> openAi(""""content":${quoted(text)}""", if (cut) "length" else "stop")
    }

    /** One tool call; the models that show their reasoning show some. */
    fun readPage(provider: LlmProvider, url: String): String = when (provider) {
        LlmProvider.ANTHROPIC -> anthropic(
            """{"type":"thinking","thinking":"Je réfléchis","signature":"signature-1"},{"type":"tool_use","id":"toolu_1","name":"readPage","input":{"url":"$url"}}""", "tool_use",
        )
        LlmProvider.OLLAMA -> ollama(""""content":"","thinking":"Je réfléchis","tool_calls":[{"function":{"name":"readPage","arguments":{"url":"$url"}}}]""")
        LlmProvider.OPENAI -> openAi(""""content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"readPage","arguments":"{\"url\":\"$url\"}"}}]""", "tool_calls")
    }

    /** The provider says no. Ollama gives no error type. */
    fun refusal(provider: LlmProvider, status: Int, type: String, message: String) = Answer(
        when (provider) {
            LlmProvider.ANTHROPIC -> """{"type":"error","error":{"type":"$type","message":${quoted(message)}}}"""
            LlmProvider.OLLAMA -> """{"error":${quoted(message)}}"""
            LlmProvider.OPENAI -> """{"error":{"type":"$type","message":${quoted(message)},"param":null,"code":null}}"""
        },
        status,
    )

    private fun quoted(text: String) = JsonPrimitive(text).toString()

    private fun anthropic(content: String, stop: String) =
        """{"id":"msg_1","type":"message","role":"assistant","model":"claude-test","content":[$content],"stop_reason":"$stop","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":5}}"""

    private fun ollama(message: String, reason: String = "stop") =
        """{"model":"local-model","created_at":"2026-12-27T10:00:00Z","message":{"role":"assistant",$message},"done":true,"done_reason":"$reason","prompt_eval_count":10,"eval_count":5}"""

    private fun openAi(message: String, finish: String) =
        """{"id":"c1","object":"chat.completion","created":1,"model":"gpt-test","choices":[{"index":0,"message":{"role":"assistant",$message},"finish_reason":"$finish"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}"""
}
