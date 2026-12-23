package lab.doppio.bloom.agents

import ai.koog.http.client.KoogHttpClientException
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.executor.clients.anthropic.AnthropicModels
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.executor.model.StructureFixingParser
import ai.koog.prompt.executor.model.executeStructured
import ai.koog.prompt.executor.ollama.client.ContextWindowStrategy
import ai.koog.prompt.executor.ollama.client.OllamaClient
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.structure.StructuredResponse
import org.slf4j.LoggerFactory
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

enum class LlmProvider {
    /** Anthropic API, paid. The default, meant for production. */
    ANTHROPIC,

    /** Local model served by Ollama: free, nothing leaves the machine. */
    OLLAMA,

    /** OpenAI or any server compatible with its API (LM Studio, llama.cpp, vLLM, OpenRouter, Mistral). */
    OPENAI,
    ;

    companion object {
        fun parse(value: String): LlmProvider = entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("LLM_PROVIDER inconnu : $value. Valeurs possibles : ${entries.joinToString { it.name.lowercase() }}")
    }
}

/**
 * @param model main model (research, writing, coach). Null: the provider's default.
 * @param fastModel reply classifier model. Null: the provider's default, otherwise the main model.
 * @param contextLength context window requested from Ollama and declared for custom models.
 */
data class LlmConfig(
    val provider: LlmProvider,
    val apiKey: String? = null,
    val baseUrl: String? = null,
    val model: String? = null,
    val fastModel: String? = null,
    val contextLength: Long = DEFAULT_CONTEXT_LENGTH,
) {
    companion object {
        const val DEFAULT_CONTEXT_LENGTH = 16_384L
    }
}

/**
 * Executor and per-task model selection. The writer and the researcher need judgement,
 * the reply classifier has to be fast and cheap. The executor is injected, so tests pass a canned one;
 * [Llm.from] builds the real one for a provider.
 *
 * @param label provider name shown in the startup summary.
 */
class Llm(
    val label: String,
    val executor: PromptExecutor,
    val research: LLModel,
    val fast: LLModel,
    val writer: LLModel = research,
) {
    /** Repairs a malformed structured answer with the fast model, [FIXING_RETRIES] times at most, instead of failing the run. */
    @PublishedApi
    internal val fixingParser: StructureFixingParser = StructureFixingParser(model = fast, retries = FIXING_RETRIES)

    /** Summary logged at startup, without secrets. */
    fun describe(): String = "$label (principal : ${research.id}, rapide : ${fast.id})"

    /** Ids of the models whose server refused a schema: they get the format in the prompt from then on. */
    @PublishedApi
    internal val promptedJson: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * One structured call. The server constrains the output to the schema of [T] when [model] declares it can.
     * A server that cannot says so with a 501 (Ollama does for a model served by its MLX runner): the same
     * call is then made with the format described in the prompt, and that choice is kept for the model.
     */
    suspend inline fun <reified T> structured(prompt: Prompt, model: LLModel): StructuredResponse<T> {
        if (model.id in promptedJson) return executor.executeStructured<T>(prompt, model.withoutSchema(), fixingParser = fixingParser).getOrThrow()
        return try {
            executor.executeStructured<T>(prompt, model, fixingParser = fixingParser).getOrThrow()
        } catch (e: Exception) {
            if (!refusesSchema(e)) throw e
            noteSchemaRefused(model)
            executor.executeStructured<T>(prompt, model.withoutSchema(), fixingParser = fixingParser).getOrThrow()
        }
    }

    @PublishedApi
    internal fun noteSchemaRefused(model: LLModel) {
        if (promptedJson.add(model.id)) {
            log.warn("Le serveur de {} ne sait pas contraindre la sortie à un schéma : le format JSON est décrit dans le prompt", model.id)
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(Llm::class.java)

        /** True when the failure is the server saying it does not implement structured output. */
        @PublishedApi
        internal fun refusesSchema(e: Throwable): Boolean =
            generateSequence(e) { it.cause }.any { it is KoogHttpClientException && it.statusCode == HttpURLConnection.HTTP_NOT_IMPLEMENTED }

        /** Builds the real executor and models for the configured provider. */
        fun from(config: LlmConfig): Llm {
            val executor: PromptExecutor
            val research: LLModel
            val fast: LLModel
            when (config.provider) {
                LlmProvider.ANTHROPIC -> {
                    val key = requireNotNull(config.apiKey) { "ANTHROPIC_API_KEY est obligatoire avec LLM_PROVIDER=anthropic" }
                    executor = MultiLLMPromptExecutor(AnthropicLLMClient(key))
                    research = config.model?.let { AnthropicModels.Sonnet_5.copy(id = it) } ?: AnthropicModels.Sonnet_5
                    fast = config.fastModel?.let { AnthropicModels.Haiku_4_5.copy(id = it) } ?: AnthropicModels.Haiku_4_5
                }
                LlmProvider.OLLAMA -> {
                    executor = MultiLLMPromptExecutor(
                        OllamaClient(
                            baseUrl = config.baseUrl ?: DEFAULT_OLLAMA_URL,
                            // Otherwise Ollama keeps its small default window and truncates the pages read by the researcher
                            contextWindowStrategy = ContextWindowStrategy.Companion.Fixed(config.contextLength),
                        ),
                    )
                    research = localModel(LLMProvider.Ollama, config.model ?: DEFAULT_OLLAMA_MODEL, config.contextLength, OLLAMA_CAPABILITIES)
                    // One model by default: loading two in memory costs more than the small one saves
                    fast = config.fastModel?.let { localModel(LLMProvider.Ollama, it, config.contextLength, OLLAMA_CAPABILITIES) } ?: research
                }
                LlmProvider.OPENAI -> {
                    val id = requireNotNull(config.model) { "LLM_MODEL est obligatoire avec LLM_PROVIDER=openai" }
                    val settings = config.baseUrl?.let { OpenAIClientSettings(baseUrl = it) } ?: OpenAIClientSettings()
                    // Local compatible servers need no key, but the header must be present
                    executor = MultiLLMPromptExecutor(OpenAILLMClient(config.apiKey ?: "not-needed", settings))
                    research = localModel(LLMProvider.OpenAI, id, config.contextLength, OPENAI_CAPABILITIES)
                    fast = config.fastModel?.let { localModel(LLMProvider.OpenAI, it, config.contextLength, OPENAI_CAPABILITIES) } ?: research
                }
            }
            // Every call goes through the meter so the tracker sees its tokens, even when the call fails later
            return Llm(config.provider.name.lowercase(), MeteredExecutor(executor), research, fast)
        }

        private const val FIXING_RETRIES = 2
        const val DEFAULT_OLLAMA_URL = "http://localhost:11434"
        const val DEFAULT_OLLAMA_MODEL = "mistral-small3.2"

        private val OLLAMA_CAPABILITIES = listOf(LLMCapability.Temperature, LLMCapability.Tools, LLMCapability.Schema.JSON.Standard)

        /** Chat Completions API: the only one every compatible server implements. */
        private val OPENAI_CAPABILITIES = listOf(
            LLMCapability.Temperature, LLMCapability.Tools, LLMCapability.ToolChoice, LLMCapability.Completion,
            LLMCapability.Schema.JSON.Standard, LLMCapability.OpenAIEndpoint.Completions,
        )

        private fun localModel(provider: LLMProvider, id: String, contextLength: Long, capabilities: List<LLMCapability>) =
            LLModel(provider = provider, id = id, capabilities = capabilities, contextLength = contextLength)
    }
}

/** The same model, declared without schema support: Koog then describes the format in the prompt. */
@PublishedApi
internal fun LLModel.withoutSchema(): LLModel = copy(capabilities = capabilities?.filterNot { it is LLMCapability.Schema })

/** Names under which agent runs are recorded in agent_runs, read back by the dashboard. */
object AgentName {
    const val REPLY_CLASSIFIER = "reply-classifier"
    const val WEEKLY_COACH = "weekly-coach"
    const val RESEARCH_EXPLORE = "research-explore"
    const val RESEARCH_SYNTHESIS = "research-synthesis"
    const val WRITER = "writer"
    const val DEMAND_REPLY = "demand-reply"
    const val DEMAND_RESEARCH = "demand-research"
}
