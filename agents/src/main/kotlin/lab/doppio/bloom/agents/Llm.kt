package lab.doppio.bloom.agents

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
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

/** The library that calls the models. Temporary: it goes away with Koog. */
enum class LlmEngine {
    KOOG,
    SPRING,
    ;

    companion object {
        fun parse(value: String): LlmEngine = entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("LLM_ENGINE inconnu : $value. Valeurs possibles : ${entries.joinToString { it.name.lowercase() }}")
    }
}

/**
 * @param baseUrl address of the server. Null: the provider's own, or this machine for Ollama.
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
    val engine: LlmEngine = DEFAULT_ENGINE,
) {
    companion object {
        const val DEFAULT_CONTEXT_LENGTH = 16_384L
        val DEFAULT_ENGINE = LlmEngine.SPRING
    }
}

/**
 * The models of Bloom, by task. The writer and the researcher need judgement, the reply classifier has to be fast
 * and cheap. The client is injected, so tests pass a scripted one; [Llm.from] builds the real one for a provider.
 *
 * @param label provider name shown in the startup summary and in the errors.
 * @param strictSchema the server wants [OutputSchema.strict] schemas.
 * @param engine the library behind [client], for the startup summary. Null: none, the client is scripted.
 */
class Llm(
    val label: String,
    private val client: ModelClient,
    val research: ModelId,
    val fast: ModelId,
    val writer: ModelId = research,
    private val strictSchema: Boolean = false,
    private val engine: LlmEngine? = null,
) {
    /** Summary logged at startup, without secrets. */
    fun describe(): String =
        "$label (principal : ${research.value}, rapide : ${fast.value}${engine?.let { ", moteur : ${it.name.lowercase()}" }.orEmpty()})"

    /** The models whose server refused a schema: they get the format in the prompt from then on. */
    internal val promptedJson: MutableSet<ModelId> = ConcurrentHashMap.newKeySet()

    /** Every call to a model goes through here: its tokens are counted even when its answer is of no use. */
    internal suspend fun call(request: ModelRequest): ModelReply {
        val reply = client.call(request)
        TokenCounter.current()?.add(reply.inputTokens, reply.outputTokens)
        if (reply.stop == StopReason.TRUNCATED) {
            log.warn("Réponse coupée à la limite de tokens : agent {}, modèle {}", currentCoroutineContext()[CoroutineName]?.name, request.model.value)
        }
        if (reply.turn.text.isNullOrEmpty() && reply.turn.toolCalls.isEmpty()) throw ModelAnswerException(label)
        return reply
    }

    /** One structured call: the answer of [model], read as a [T]. */
    suspend inline fun <reified T> structured(system: String, user: String, model: ModelId): T = structured(serializer<T>(), system, user, model)

    /** A malformed answer is repaired by the fast model, [REPAIRS] times at most, instead of failing the run. */
    suspend fun <T> structured(type: KSerializer<T>, system: String, user: String, model: ModelId): T {
        val plain = OutputSchema.of(type.descriptor)
        val native = if (strictSchema) plain.strict() else plain
        val question = listOf(Turn.System(system), Turn.User(user))
        var answer = ask(model, native, question, withoutSchema = question + Turn.User(StructuredTexts.format(plain)))
        val described = if (model in promptedJson) plain else native
        repeat(REPAIRS) {
            val error = try {
                return ModelJson.decode(type, answer)
            } catch (e: SerializationException) {
                e.message.orEmpty()
            }
            val repair = listOf(Turn.System(StructuredTexts.repairSystem(described)), Turn.User(StructuredTexts.repairUser(error, answer)))
            answer = ask(fast, native, repair, withoutSchema = repair)
        }
        return try {
            ModelJson.decode(type, answer)
        } catch (_: SerializationException) {
            // The parser quotes the answer in its message: it must not reach the run log
            throw ModelAnswerException(label)
        }
    }

    /**
     * The server constrains the output to [schema]. One that cannot says so with a 501 (Ollama does for a model
     * served by its MLX runner): the call is then made with [withoutSchema], and that choice is kept for the model.
     */
    private suspend fun ask(model: ModelId, schema: OutputSchema, turns: List<Turn>, withoutSchema: List<Turn>): String {
        if (model !in promptedJson) {
            try {
                return call(ModelRequest(model, turns, schema = schema)).turn.text.orEmpty()
            } catch (e: ModelHttpException) {
                if (e.status != HttpURLConnection.HTTP_NOT_IMPLEMENTED) throw e
                if (promptedJson.add(model)) {
                    log.warn("Le serveur de {} ne sait pas contraindre la sortie à un schéma : le format JSON est décrit dans le prompt", model.value)
                }
            }
        }
        return call(ModelRequest(model, withoutSchema)).turn.text.orEmpty()
    }

    companion object {
        private val log = LoggerFactory.getLogger(Llm::class.java)
        private const val REPAIRS = 2
        internal const val DEFAULT_ANTHROPIC_URL = "https://api.anthropic.com"
        internal const val DEFAULT_OPENAI_URL = "https://api.openai.com"
        const val DEFAULT_OLLAMA_URL = "http://localhost:11434"
        const val DEFAULT_OLLAMA_MODEL = "mistral-small3.2"

        /** Builds the real client and models for the configured provider. */
        fun from(config: LlmConfig): Llm = when (config.engine) {
            LlmEngine.KOOG -> koogLlm(config)
            LlmEngine.SPRING -> springLlm(config)
        }
    }
}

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
