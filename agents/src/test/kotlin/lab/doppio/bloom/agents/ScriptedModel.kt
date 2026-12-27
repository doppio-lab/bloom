package lab.doppio.bloom.agents

/**
 * A model that follows a script, in Bloom's own words: no type of the LLM library here, so a test written with it
 * says what Bloom relies on and outlives the library. [scriptedLlm] plugs it into the library in use.
 */
class ScriptedModel(private val answer: suspend (call: ReceivedCall, number: Int) -> ScriptedAnswer) {
    /** Answers in this order; the last one repeats. */
    constructor(vararg answers: ScriptedAnswer) : this({ _, number -> answers[minOf(number, answers.size) - 1] })

    val calls = mutableListOf<ReceivedCall>()

    suspend fun next(call: ReceivedCall): ScriptedAnswer {
        calls += call
        return answer(call, calls.size)
    }
}

sealed interface ScriptedAnswer

/** What the model answers: a text, tool calls, or both, and what the call cost. */
data class Reply(
    val text: String? = null,
    val tools: List<AskedTool> = emptyList(),
    val inputTokens: Int = 10,
    val outputTokens: Int = 5,
) : ScriptedAnswer

/** The call fails before any answer. */
data class Failure(val error: Exception) : ScriptedAnswer

/** A tool call. [arguments] is raw text, so that broken JSON can be scripted too. */
data class AskedTool(val name: String, val arguments: String)

/** What one call sent to the model. */
data class ReceivedCall(val model: String, val offeredTools: List<String>, val schemaSent: Boolean, val turns: List<ReceivedTurn>) {
    val system: String get() = turns.first { it.role == "system" }.text
    val userTexts: List<String> get() = turns.filter { it.role == "user" && it.text.isNotEmpty() }.map { it.text }

    /** The results of the tools asked for by the previous answer. */
    val lastResults: List<ToolResult> get() = turns.last().results
}

data class ReceivedTurn(val role: String, val text: String, val results: List<ToolResult> = emptyList())
data class ToolResult(val tool: String, val text: String)

fun ask(tool: String, arguments: String) = Reply(tools = listOf(AskedTool(tool, arguments)))
fun readPage(url: String) = AskedTool("readPage", """{"url":"$url"}""")
fun recordQuote(url: String, quote: String, category: String = "HIRING") =
    AskedTool("recordQuote", """{"url":"$url","quote":"$quote","meaning":"à retenir","category":"$category"}""")
