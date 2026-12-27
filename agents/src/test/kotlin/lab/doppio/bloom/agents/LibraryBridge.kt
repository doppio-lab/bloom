package lab.doppio.bloom.agents

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.anthropic.AnthropicClientSettings
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.executor.clients.anthropic.AnthropicModels
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Instant as KInstant

/*
 * The only file of the freeze tests that knows the LLM library. When the library changes, this file changes and the
 * tests do not.
 */

const val MAIN_MODEL = "main-model"
const val FAST_MODEL = "fast-model"

/** An [Llm] whose answers come from [script]. [schema]: the server can constrain its output to a schema. */
fun scriptedLlm(script: ScriptedModel, schema: Boolean = false): Llm {
    fun model(id: String) = LLModel(
        provider = LLMProvider.Ollama,
        id = id,
        capabilities = if (schema) listOf(LLMCapability.Schema.JSON.Standard) else emptyList(),
        contextLength = 8_192,
    )
    return Llm("scripted", MeteredExecutor(ScriptedExecutor(script)), research = model(MAIN_MODEL), fast = model(FAST_MODEL))
}

/** The real client of [provider], sent to a local server. */
fun httpLlm(provider: LlmProvider, url: String): Llm = when (provider) {
    // Llm.from has no address setting for Anthropic: same client, same models, another address
    LlmProvider.ANTHROPIC -> Llm(
        "anthropic",
        MeteredExecutor(MultiLLMPromptExecutor(AnthropicLLMClient("test-key", AnthropicClientSettings(baseUrl = url)))),
        AnthropicModels.Sonnet_5,
        AnthropicModels.Haiku_4_5,
    )
    LlmProvider.OLLAMA -> Llm.from(LlmConfig(provider, baseUrl = url, model = "local-model"))
    LlmProvider.OPENAI -> Llm.from(LlmConfig(provider, apiKey = "test-key", baseUrl = url, model = "gpt-test"))
}

/** One structured call to the main model. */
suspend inline fun <reified T> Llm.askFor(system: String, user: String): T =
    structured<T>(prompt("freeze") { system(system); user(user) }, research).data

private class ScriptedExecutor(private val script: ScriptedModel) : PromptExecutor() {
    override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Message.Assistant {
        val call = ReceivedCall(model.id, tools.map { it.name }, prompt.params.schema != null, prompt.messages.map(::received))
        return when (val answer = script.next(call)) {
            is Failure -> throw answer.error
            is Reply -> Message.Assistant(
                parts = listOfNotNull(answer.text?.let { MessagePart.Text(it) }) +
                    answer.tools.mapIndexed { i, t -> MessagePart.Tool.Call(id = "call-${script.calls.size}-$i", tool = t.name, args = t.arguments) },
                metaInfo = ResponseMetaInfo(KInstant.fromEpochSeconds(0), inputTokensCount = answer.inputTokens, outputTokensCount = answer.outputTokens),
            )
        }
    }

    private fun received(message: Message) = ReceivedTurn(
        role = message.role.name.lowercase(),
        text = message.textContent(),
        results = message.parts.filterIsInstance<MessagePart.Tool.Result>().map { ToolResult(it.tool, it.output) },
    )

    override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
    override suspend fun moderate(prompt: Prompt, model: LLModel): ModerationResult = error("not used")
    override fun close() {}
}
