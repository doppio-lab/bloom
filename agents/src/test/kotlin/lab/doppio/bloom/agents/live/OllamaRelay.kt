package lab.doppio.bloom.agents.live

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Stands between an engine and Ollama. It limits each answer to [maxTokens], which neither engine does: one generation
 * once ran for over 11 minutes. It also keeps what Ollama counted, in the same way for both engines.
 *
 * @param script what the engine receives in place of the answers of the model, so that two engines hold the same
 * conversation. Ollama still reads each request and counts its tokens.
 */
class OllamaRelay(private val ollama: String, private val maxTokens: Int, private val script: List<String> = emptyList()) : AutoCloseable {
    /** @param promptTokens as counted by Ollama. Null: it did not say. */
    class Call(val status: Int, val promptTokens: Int?, val cut: Boolean)

    val calls = CopyOnWriteArrayList<Call>()
    private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = threads
        server.createContext("/") { exchange -> exchange.use(::forward) }
        server.start()
    }

    private fun forward(exchange: HttpExchange) {
        val body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
        val options = JsonObject(body["options"]?.jsonObject.orEmpty() + ("num_predict" to JsonPrimitive(maxTokens)))
        val request = HttpRequest.newBuilder(URI(ollama + exchange.requestURI.path)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JsonObject(body + ("options" to options)).toString())).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        val answer = response.body()
        val counted = if (response.statusCode() == 200) Json.parseToJsonElement(answer).jsonObject else null
        calls += Call(response.statusCode(), counted?.get("prompt_eval_count")?.jsonPrimitive?.intOrNull, counted?.get("done_reason")?.jsonPrimitive?.content == "length")

        val given = if (counted == null || script.isEmpty()) answer else script[minOf(calls.size, script.size) - 1]
        try {
            val bytes = given.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(response.statusCode(), bytes.size.toLong())
            exchange.responseBody.write(bytes)
        } catch (_: IOException) {
            // The engine gave up in the meantime: its run says so
        }
    }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }
}
