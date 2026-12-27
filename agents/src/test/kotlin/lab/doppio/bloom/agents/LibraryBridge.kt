package lab.doppio.bloom.agents

import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import kotlinx.serialization.serializer
import java.time.Duration

/*
 * Where the freeze tests meet the code that calls the models. The only test file that knows the LLM library: when the
 * library changes, this file changes and the tests do not.
 */

const val MAIN_MODEL = "main-model"
const val FAST_MODEL = "fast-model"

/** An [Llm] whose answers come from [script]. [schema]: the server can constrain its output to a schema. */
fun scriptedLlm(script: ScriptedModel, schema: Boolean = false): Llm {
    val client = ModelClient { request ->
        val call = ReceivedCall(request.model.value, request.tools.map { it.name }, request.schema != null, request.turns.map(::received))
        when (val answer = script.next(call)) {
            is Failure -> throw answer.error
            is Reply -> ModelReply(
                Turn.Assistant(answer.text, answer.tools.mapIndexed { i, t -> ToolCall("call-${script.calls.size}-$i", t.name, t.arguments) }),
                if (answer.tools.isEmpty()) StopReason.END else StopReason.TOOL_CALLS,
                answer.inputTokens,
                answer.outputTokens,
            )
        }
    }
    return Llm("scripted", client, research = ModelId(MAIN_MODEL), fast = ModelId(FAST_MODEL)).also {
        // As after a server that refused a schema for both models
        if (!schema) it.promptedJson += listOf(it.research, it.fast)
    }
}

private fun received(turn: Turn) = when (turn) {
    is Turn.System -> ReceivedTurn("system", turn.text)
    is Turn.User -> ReceivedTurn("user", turn.text)
    is Turn.Assistant -> ReceivedTurn("assistant", turn.text.orEmpty())
    is Turn.ToolAnswers -> ReceivedTurn("tool", "", turn.answers.map { ToolResult(it.call.name, it.text) })
}

/** The library that sends the calls. */
enum class Engine { KOOG, SPRING }

/** The real client of [provider], sent to a local server. */
fun httpLlm(provider: LlmProvider, url: String, timeoutMs: Long? = null, engine: Engine = Engine.KOOG): Llm {
    val config = httpConfig(provider, url)
    return when (engine) {
        Engine.KOOG -> if (timeoutMs == null) koogLlm(config) else koogLlm(config, ConnectionTimeoutConfig(requestTimeoutMillis = timeoutMs))
        Engine.SPRING -> if (timeoutMs == null) springLlm(config) else springLlm(config, Duration.ofMillis(timeoutMs))
    }
}

fun httpConfig(provider: LlmProvider, url: String) = when (provider) {
    LlmProvider.ANTHROPIC -> LlmConfig(provider, apiKey = "test-key", baseUrl = url)
    LlmProvider.OLLAMA -> LlmConfig(provider, baseUrl = url, model = "local-model")
    LlmProvider.OPENAI -> LlmConfig(provider, apiKey = "test-key", baseUrl = url, model = "gpt-test")
}

/** One structured call to the main model. */
suspend inline fun <reified T> Llm.askFor(system: String, user: String): T = structured(serializer<T>(), system, user, research)
