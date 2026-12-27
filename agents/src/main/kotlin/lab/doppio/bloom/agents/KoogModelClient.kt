package lab.doppio.bloom.agents

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.http.client.KoogHttpClientException
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.executor.clients.LLMClientException
import ai.koog.prompt.executor.clients.anthropic.AnthropicClientSettings
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.executor.clients.anthropic.AnthropicModels
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.ollama.client.ContextWindowStrategy
import ai.koog.prompt.executor.ollama.client.OllamaClient
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.params.LLMParams
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.SocketTimeoutException

/** The only file that knows Koog: turns Bloom's requests into its messages, and its answers and errors into ours. */
internal class KoogModelClient(private val provider: String, private val client: LLMClient, models: List<LLModel>) : ModelClient {
    private val log = LoggerFactory.getLogger(javaClass)
    private val models = models.associateBy { ModelId(it.id) }

    /** Koog's own message, sent back as it came: it holds the signed thinking. */
    private class KoogPart(val message: Message.Assistant) : ProviderPart

    override suspend fun call(request: ModelRequest): ModelReply {
        val schema = request.schema?.let { LLMParams.Schema.JSON.Standard(it.name, it.json) }
        val prompt = Prompt(request.turns.map(::message), "bloom", LLMParams(schema = schema))
        val answer = try {
            client.execute(prompt, models.getValue(request.model), request.tools.map(::descriptor))
        } catch (e: Exception) {
            // Cancelled: it must come out as such, whatever the closed connection threw
            currentCoroutineContext().ensureActive()
            throw translated(e)
        }
        return reply(answer, request.model)
    }

    /** Koog copies the response into the message of its errors: only the status and the type of the error are kept. */
    private fun translated(e: Exception): Exception {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).toList()
        val refusal = causes.filterIsInstance<KoogHttpClientException>().firstOrNull { it.statusCode != null }
        val status = refusal?.statusCode
        return when {
            status != null -> {
                log.warn("{} a refusé un appel : HTTP {}, type d'erreur : {}", provider, status, errorType(refusal.errorBody) ?: "non indiqué")
                ModelHttpException(status, provider)
            }
            causes.any { it is HttpRequestTimeoutException || it is SocketTimeoutException || it is TimeoutCancellationException } -> ModelTimeoutException(provider, e)
            causes.any { it is IOException || it is CancellationException } -> ModelNetworkException(provider, e)
            causes.any { it is LLMClientException || it is SerializationException } -> {
                log.warn("Réponse illisible de {} : {}", provider, causes.joinToString { it.javaClass.simpleName })
                ModelAnswerException(provider)
            }
            // Refused by Koog before any request, such as a model it does not know: no answer to hide
            else -> e
        }
    }

    /** The provider's own code for the error, when it looks like one: never its message, which can quote the request. */
    private fun errorType(body: String?): String? = runCatching {
        val error = Json.parseToJsonElement(body.orEmpty()).jsonObject.getValue("error").jsonObject
        (error["type"] ?: error["code"])?.jsonPrimitive?.contentOrNull?.takeIf { ERROR_TYPE.matches(it) }
    }.getOrNull()

    private companion object {
        val ERROR_TYPE = Regex("[A-Za-z0-9_.-]{1,60}")

        /** Enough for any chain of causes, and an end for one that loops. */
        const val MAX_CAUSES = 20
    }

    private fun message(turn: Turn): Message = when (turn) {
        is Turn.System -> Message.System(MessagePart.Text(turn.text), RequestMetaInfo.Empty)
        is Turn.User -> Message.User(MessagePart.Text(turn.text), RequestMetaInfo.Empty)
        is Turn.Assistant -> (turn.providerPart as KoogPart).message
        is Turn.ToolAnswers -> Message.User(
            turn.answers.map { MessagePart.Tool.Result(id = it.call.id, tool = it.call.name, output = it.text, isError = it.failed) },
            RequestMetaInfo.Empty,
        )
    }

    private fun descriptor(tool: ToolSpec) = ToolDescriptor(
        name = tool.name,
        description = tool.description,
        requiredParameters = tool.parameters.getValue("properties").jsonObject.map { (name, schema) ->
            fun text(key: String) = schema.jsonObject.getValue(key).jsonPrimitive.content
            val type = when (val type = text("type")) {
                "string" -> ToolParameterType.String
                "integer" -> ToolParameterType.Integer
                else -> error("Type $type of ${tool.name}.$name has no Koog equivalent here")
            }
            ToolParameterDescriptor(name, text("description"), type)
        },
    )

    private fun reply(message: Message.Assistant, model: ModelId): ModelReply {
        val usage = message.metaInfo
        if (usage.inputTokensCount == null && usage.outputTokensCount == null) {
            log.warn("{} n'a pas indiqué les tokens d'un appel à {} : il échappe au budget du jour", provider, model.value)
        }
        val texts = message.parts.filterIsInstance<MessagePart.Text>()
        return ModelReply(
            turn = Turn.Assistant(
                text = texts.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.text },
                toolCalls = message.parts.filterIsInstance<MessagePart.Tool.Call>().map { ToolCall(it.id, it.tool, it.args) },
                providerPart = KoogPart(message),
            ),
            stop = when (message.finishReason) {
                "end_turn", "stop_sequence", "stop" -> StopReason.END
                "tool_use", "tool_calls" -> StopReason.TOOL_CALLS
                "max_tokens", "length" -> StopReason.TRUNCATED
                else -> StopReason.OTHER
            },
            inputTokens = usage.inputTokensCount ?: 0,
            outputTokens = usage.outputTokensCount ?: 0,
        )
    }
}

private const val DEFAULT_ANTHROPIC_URL = "https://api.anthropic.com"
private const val DEFAULT_OPENAI_URL = "https://api.openai.com"

private val OLLAMA_CAPABILITIES = listOf(LLMCapability.Temperature, LLMCapability.Tools, LLMCapability.Schema.JSON.Standard)

/** Chat Completions API: the only one every compatible server implements. */
private val OPENAI_CAPABILITIES = listOf(
    LLMCapability.Temperature, LLMCapability.Tools, LLMCapability.ToolChoice, LLMCapability.Completion,
    LLMCapability.Schema.JSON.Standard, LLMCapability.OpenAIEndpoint.Completions,
)

/** The client and the models of the configured provider, on Koog. */
internal fun koogLlm(config: LlmConfig, timeouts: ConnectionTimeoutConfig = ConnectionTimeoutConfig()): Llm {
    fun localModel(provider: LLMProvider, id: String, capabilities: List<LLMCapability>) = LLModel(provider, id, capabilities, config.contextLength)

    val client: LLMClient
    val research: LLModel
    val fast: LLModel
    when (config.provider) {
        LlmProvider.ANTHROPIC -> {
            val key = requireNotNull(config.apiKey) { "ANTHROPIC_API_KEY est obligatoire avec LLM_PROVIDER=anthropic" }
            client = AnthropicLLMClient(key, AnthropicClientSettings(baseUrl = config.baseUrl ?: DEFAULT_ANTHROPIC_URL, timeoutConfig = timeouts))
            research = config.model?.let { AnthropicModels.Sonnet_5.copy(id = it) } ?: AnthropicModels.Sonnet_5
            fast = config.fastModel?.let { AnthropicModels.Haiku_4_5.copy(id = it) } ?: AnthropicModels.Haiku_4_5
        }
        LlmProvider.OLLAMA -> {
            client = OllamaClient(
                baseUrl = config.baseUrl ?: Llm.DEFAULT_OLLAMA_URL,
                // Otherwise Ollama keeps its small default window and truncates the pages read by the researcher
                contextWindowStrategy = ContextWindowStrategy.Companion.Fixed(config.contextLength),
                timeoutConfig = timeouts,
            )
            research = localModel(LLMProvider.Ollama, config.model ?: Llm.DEFAULT_OLLAMA_MODEL, OLLAMA_CAPABILITIES)
            // One model by default: loading two in memory costs more than the small one saves
            fast = config.fastModel?.let { localModel(LLMProvider.Ollama, it, OLLAMA_CAPABILITIES) } ?: research
        }
        LlmProvider.OPENAI -> {
            val id = requireNotNull(config.model) { "LLM_MODEL est obligatoire avec LLM_PROVIDER=openai" }
            // Local compatible servers need no key, but the header must be present
            client = OpenAILLMClient(config.apiKey ?: "not-needed", OpenAIClientSettings(baseUrl = config.baseUrl ?: DEFAULT_OPENAI_URL, timeoutConfig = timeouts))
            research = localModel(LLMProvider.OpenAI, id, OPENAI_CAPABILITIES)
            fast = config.fastModel?.let { localModel(LLMProvider.OpenAI, it, OPENAI_CAPABILITIES) } ?: research
        }
    }
    val label = config.provider.name.lowercase()
    return Llm(label, KoogModelClient(label, client, listOf(research, fast)), ModelId(research.id), ModelId(fast.id), strictSchema = config.provider != LlmProvider.OLLAMA)
}
