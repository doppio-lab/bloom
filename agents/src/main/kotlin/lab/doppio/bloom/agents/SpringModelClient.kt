package lab.doppio.bloom.agents

import com.anthropic.errors.AnthropicServiceException
import com.fasterxml.jackson.core.JacksonException
import com.openai.errors.OpenAIServiceException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.slf4j.LoggerFactory
import org.springframework.ai.anthropic.AnthropicChatModel
import org.springframework.ai.anthropic.AnthropicChatOptions
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.Message
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.ToolResponseMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.messages.part.TextPart
import org.springframework.ai.chat.metadata.FinishReasonCategory
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.ollama.OllamaChatModel
import org.springframework.ai.ollama.api.OllamaApi
import org.springframework.ai.ollama.api.OllamaChatOptions
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.ai.tool.ToolCallback
import org.springframework.ai.tool.definition.ToolDefinition
import org.springframework.core.retry.RetryPolicy
import org.springframework.core.retry.RetryTemplate
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.io.IOException
import java.io.InterruptedIOException
import java.net.http.HttpClient
import java.net.http.HttpTimeoutException
import java.time.Duration

/** The only file that knows Spring AI: turns Bloom's requests into its messages, and its answers and errors into ours. */
internal class SpringModelClient(
    private val provider: String,
    private val model: ChatModel,
    /** The provider wants its own turns back as they came, with the signed thinking. The others get the text and the tool calls. */
    private val sendsBackThinking: Boolean,
    private val options: (ModelRequest) -> ChatOptions,
) : ModelClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private class SpringPart(val message: AssistantMessage) : ProviderPart

    override suspend fun call(request: ModelRequest): ModelReply {
        val prompt = Prompt(request.turns.map(::message), options(request))
        val answer = try {
            cancellable { model.call(prompt) }
        } catch (e: Exception) {
            // Cancelled: it must come out as such, whatever the closed connection threw
            currentCoroutineContext().ensureActive()
            throw translated(e)
        }
        return reply(answer, request.model)
    }

    /**
     * The call blocks a thread, which a cancellation interrupts. That is enough for Ollama's client; the one of the two
     * SDKs ignores it, so its HTTP call is cancelled too.
     */
    private suspend fun <T> cancellable(block: () -> T): T = coroutineScope {
        val call = SingleCalls.Handle()
        // Undispatched: it waits before the call starts
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        runInterruptible(Dispatchers.IO) { SingleCalls.tracked(call, block) }.also { watcher.cancel() }
    }

    /** The libraries copy the response into the message of their errors: only the status and the type of the error are kept. */
    private fun translated(e: Exception): ModelException {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).toList()
        return causes.firstNotNullOfOrNull(::refusal) ?: when {
            causes.any { it is InterruptedIOException || it is HttpTimeoutException } -> ModelTimeoutException(provider, e)
            // Jackson's errors are IOExceptions too, and quote what they could not read
            causes.any { it is IOException && it !is JacksonException } -> ModelNetworkException(provider, e)
            else -> {
                log.warn("Réponse illisible de {} : {}", provider, causes.joinToString { it.javaClass.simpleName })
                ModelAnswerException(provider)
            }
        }
    }

    private fun refusal(e: Throwable): ModelHttpException? = when (e) {
        is AnthropicServiceException -> Refusal.of(provider, e.statusCode(), e.type().map { it.toString() }.orElse(null))
        is OpenAIServiceException -> Refusal.of(provider, e.statusCode(), e.type().or { e.code() }.orElse(null))
        is OllamaRefusal -> Refusal.of(provider, e.status, e.type)
        else -> null
    }

    private fun message(turn: Turn): Message = when (turn) {
        is Turn.System -> SystemMessage(turn.text)
        is Turn.User -> UserMessage(turn.text)
        is Turn.Assistant -> (turn.providerPart as SpringPart).message
        is Turn.ToolAnswers -> ToolResponseMessage.builder()
            .responses(turn.answers.map { ToolResponseMessage.ToolResponse(it.call.id.orEmpty(), it.call.name, it.text) })
            .build()
    }

    private fun reply(answer: ChatResponse, model: ModelId): ModelReply {
        val inputTokens = answer.metadata.usage.promptTokens
        val outputTokens = answer.metadata.usage.completionTokens
        if (inputTokens == 0 && outputTokens == 0) {
            log.warn("{} n'a pas indiqué les tokens d'un appel à {} : il échappe au budget du jour", provider, model.value)
        }
        val message = answer.result?.output
        val text = message?.parts?.filterIsInstance<TextPart>()?.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.text() }
        val toolCalls = message?.toolCalls.orEmpty()
        return ModelReply(
            turn = Turn.Assistant(
                text = text,
                toolCalls = toolCalls.map { ToolCall(it.id(), it.name(), it.arguments()) },
                providerPart = SpringPart(if (sendsBackThinking && message != null) message else AssistantMessage.builder().content(text).toolCalls(toolCalls).build()),
            ),
            stop = when (answer.result?.metadata?.finishReasonCategory) {
                FinishReasonCategory.COMPLETED -> StopReason.END
                FinishReasonCategory.TOOL_CALL -> StopReason.TOOL_CALLS
                FinishReasonCategory.TRUNCATED -> StopReason.TRUNCATED
                else -> StopReason.OTHER
            },
            inputTokens = inputTokens,
            outputTokens = outputTokens,
        )
    }

    private companion object {
        /** Enough for any chain of causes, and an end for one that loops. */
        const val MAX_CAUSES = 20
    }
}

/** What a model reads about a tool. Bloom runs its tools itself. */
private class DescribedTool(private val tool: ToolSpec, private val parameters: JsonObject = tool.parameters) : ToolCallback {
    override fun getToolDefinition(): ToolDefinition =
        ToolDefinition.builder().name(tool.name).description(tool.description).inputSchema(parameters.toString()).build()

    override fun call(toolInput: String): String = error("${tool.name} is run by ToolLoop, not by Spring AI")
}

/**
 * What the two SDKs do not let us ask of OkHttp. It gives the HTTP call in progress to the coroutine that waits for it,
 * so that a cancellation closes the connection. And it has each request sent once: OkHttp sends one again by itself on a
 * dropped connection, on a 408 and on some 503, even when the SDK is told not to retry.
 */
private object SingleCalls : Interceptor {
    class Handle {
        @Volatile private var cancelled = false
        @Volatile private var call: Call? = null

        fun cancel() {
            cancelled = true
            call?.cancel()
        }

        fun started(call: Call) {
            this.call = call
            if (cancelled) throw IOException("Cancelled before it was sent")
        }
    }

    private val current = ThreadLocal<Handle?>()

    fun <T> tracked(handle: Handle, block: () -> T): T {
        current.set(handle)
        try {
            return block()
        } finally {
            current.remove()
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        current.get()?.started(chain.call())
        val request = chain.request()
        return chain.proceed(request.newBuilder().method(request.method, request.body?.let(::SentOnce)).build())
    }

    private class SentOnce(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }
}

/** Spring AI only keeps the status in a message, next to the response. */
private class OllamaRefusal(val status: Int, val type: String?) : RuntimeException("HTTP $status")

private val OLLAMA_REFUSALS = ClientHttpRequestInterceptor { request, body, execution ->
    val response = execution.execute(request, body)
    if (response.statusCode.isError) throw response.use { OllamaRefusal(it.statusCode.value(), Refusal.typeIn(it.body.readBytes().decodeToString())) }
    response
}

/** A generation on a slow machine can take minutes. */
private val CALL_TIMEOUT = Duration.ofMinutes(15)
private val CONNECT_TIMEOUT = Duration.ofSeconds(60)

private const val ANTHROPIC_MODEL = "claude-sonnet-5"
private const val ANTHROPIC_FAST_MODEL = "claude-haiku-4-5"
private const val ANTHROPIC_MAX_TOKENS = 2048

/**
 * The client and the models of the configured provider, on Spring AI. Left to itself, Spring AI sends a failed call again
 * and takes a missing address or key from the environment: everything it would decide is set here.
 */
internal fun springLlm(config: LlmConfig, timeout: Duration = CALL_TIMEOUT): Llm {
    fun url(default: String) = (config.baseUrl ?: default).trimEnd('/')
    fun tools(request: ModelRequest) = request.tools.map { DescribedTool(it) }
    fun schema(request: ModelRequest) = request.schema?.json?.toString()

    val label = config.provider.name.lowercase()
    val client: ModelClient
    val research: String
    val fast: String
    when (config.provider) {
        LlmProvider.ANTHROPIC -> {
            val key = requireNotNull(config.apiKey) { "ANTHROPIC_API_KEY est obligatoire avec LLM_PROVIDER=anthropic" }
            research = config.model ?: ANTHROPIC_MODEL
            fast = config.fastModel ?: ANTHROPIC_FAST_MODEL
            val model = AnthropicChatModel.builder()
                .options(AnthropicChatOptions.builder().baseUrl(url(Llm.DEFAULT_ANTHROPIC_URL)).apiKey(key).model(research).maxRetries(0).timeout(timeout).build())
                // No idle connection: the server may have closed it in the meantime, and the call would fail for nothing
                .httpClientBuilderCustomizer { it.maxIdleConnections(0).keepAliveDuration(Duration.ofSeconds(1)).interceptor(SingleCalls) }
                .build()
            client = SpringModelClient(label, model, sendsBackThinking = true) { request ->
                AnthropicChatOptions.builder().model(request.model.value).maxTokens(ANTHROPIC_MAX_TOKENS)
                    .outputSchema(schema(request)).toolCallbacks(tools(request)).build()
            }
        }
        LlmProvider.OLLAMA -> {
            research = config.model ?: Llm.DEFAULT_OLLAMA_MODEL
            // One model by default: loading two in memory costs more than the small one saves
            fast = config.fastModel ?: research
            val http = JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply { setReadTimeout(timeout) }
            val api = OllamaApi.builder().baseUrl(url(Llm.DEFAULT_OLLAMA_URL)).restClientBuilder(RestClient.builder().requestFactory(http).requestInterceptor(OLLAMA_REFUSALS)).build()
            val model = OllamaChatModel.builder().ollamaApi(api).options(OllamaChatOptions.builder().model(research).build())
                .retryTemplate(RetryTemplate(RetryPolicy.withMaxRetries(0))).build()
            client = SpringModelClient(label, model, sendsBackThinking = false) { request ->
                // As Koog does: a local model reads the parameters as they are, with the name and the description repeated in them
                val tools = request.tools.map { DescribedTool(it, JsonObject(it.parameters + mapOf("title" to JsonPrimitive(it.name), "description" to JsonPrimitive(it.description)))) }
                // Otherwise Ollama keeps its small default window and truncates the pages read by the researcher
                OllamaChatOptions.builder().model(request.model.value).numCtx(Math.toIntExact(config.contextLength))
                    .outputSchema(schema(request)).toolCallbacks(tools).build()
            }
        }
        LlmProvider.OPENAI -> {
            research = requireNotNull(config.model) { "LLM_MODEL est obligatoire avec LLM_PROVIDER=openai" }
            fast = config.fastModel ?: research
            val model = OpenAiChatModel.builder()
                // Local compatible servers need no key, but the header must be present
                .options(OpenAiChatOptions.builder().baseUrl(url(Llm.DEFAULT_OPENAI_URL) + "/v1").apiKey(config.apiKey ?: "not-needed").model(research).maxRetries(0).timeout(timeout).build())
                .httpClientBuilderCustomizer { it.maxIdleConnections(0).keepAliveDuration(Duration.ofSeconds(1)).interceptor(SingleCalls) }
                .build()
            client = SpringModelClient(label, model, sendsBackThinking = false) { request ->
                OpenAiChatOptions.builder().model(request.model.value).outputSchema(schema(request)).toolCallbacks(tools(request)).build()
            }
        }
    }
    return Llm(label, client, ModelId(research), ModelId(fast), strictSchema = config.provider != LlmProvider.OLLAMA, engine = LlmEngine.SPRING)
}
