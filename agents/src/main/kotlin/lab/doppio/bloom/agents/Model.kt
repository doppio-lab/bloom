package lab.doppio.bloom.agents

import kotlinx.serialization.json.JsonObject

/** One model, one call. No loop, no repair, no retry: those belong to Bloom. */
fun interface ModelClient {
    /** @throws ModelException when the provider refuses, does not answer or answers something unreadable. */
    suspend fun call(request: ModelRequest): ModelReply
}

/** A model, by the id its provider gives it. */
@JvmInline
value class ModelId(val value: String)

/** @param schema what the server must constrain its answer to. Null: free text, or a format described in [turns]. */
class ModelRequest(val model: ModelId, val turns: List<Turn>, val tools: List<ToolSpec> = emptyList(), val schema: OutputSchema? = null)

class ModelReply(val turn: Turn.Assistant, val stop: StopReason, val inputTokens: Int, val outputTokens: Int)

enum class StopReason { END, TOOL_CALLS, TRUNCATED, OTHER }

/** One message of a conversation with a model. */
sealed interface Turn {
    class System(val text: String) : Turn
    class User(val text: String) : Turn
    class Assistant(val text: String?, val toolCalls: List<ToolCall> = emptyList(), val providerPart: ProviderPart? = null) : Turn

    /** The answers to every tool call of the turn before, in the same order. */
    class ToolAnswers(val answers: List<ToolAnswer>) : Turn
}

/** @param arguments the JSON the model wrote, not checked yet. */
class ToolCall(val id: String?, val name: String, val arguments: String)

class ToolAnswer(val call: ToolCall, val text: String, val failed: Boolean = false)

/** What a provider needs back with its own turn, such as Anthropic's signed thinking. Read by its adapter only. */
interface ProviderPart

/**
 * A call that gave no usable answer. The message is stored in agent_runs and shown: it never holds what the provider
 * answered. The two errors that come with a response carry no cause, because the library quotes the response in it.
 */
sealed class ModelException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class ModelHttpException(val status: Int, provider: String) : ModelException("HTTP $status ($provider)")
class ModelTimeoutException(provider: String, cause: Throwable) : ModelException("Timeout ($provider)", cause)
class ModelNetworkException(provider: String, cause: Throwable) : ModelException("Network failure ($provider)", cause)
class ModelAnswerException(provider: String) : ModelException("Empty or unreadable answer ($provider)")
