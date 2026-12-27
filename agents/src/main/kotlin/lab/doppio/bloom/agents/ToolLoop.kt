package lab.doppio.bloom.agents

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer

/**
 * A tool a model may ask for: what the model reads about it, and the code that answers.
 *
 * @param parameters the JSON schema of its arguments.
 */
class ToolSpec private constructor(val name: String, val description: String, val parameters: JsonObject, internal val answer: suspend (arguments: String) -> String) {
    companion object {
        /** A tool whose arguments are the fields of [A], each with its [Described] text. */
        inline fun <reified A> of(name: String, description: String, noinline answer: suspend (A) -> String): ToolSpec =
            of(name, description, serializer<A>(), answer)

        fun <A> of(name: String, description: String, type: KSerializer<A>, answer: suspend (A) -> String): ToolSpec =
            ToolSpec(name, description, OutputSchema.ofArguments(type.descriptor)) { answer(arguments(type, it)) }

        fun withoutArguments(name: String, description: String, answer: suspend () -> String): ToolSpec =
            ToolSpec(name, description, OutputSchema.ofArguments(NO_ARGUMENTS)) { answer() }

        private val NO_ARGUMENTS: SerialDescriptor = buildClassSerialDescriptor("NoArguments")

        private fun <A> arguments(type: KSerializer<A>, json: String): A = try {
            ModelJson.json.decodeFromString(type, json)
        } catch (_: IllegalArgumentException) {
            // The parser's own message names Kotlin classes: the model only needs to know what to send
            val expected = OutputSchema.ofArguments(type.descriptor).getValue("properties").jsonObject.entries
                .joinToString { (field, schema) -> "$field (${schema.jsonObject.getValue("type").jsonPrimitive.content})" }
            throw IllegalArgumentException("invalid arguments. Expected: $expected")
        }
    }
}

/**
 * Lets a model use [tools] until it answers with a text. [maxCalls] counts the calls to the model: the tools asked
 * for by the last one still run, because they may record something, then the loop fails.
 */
internal class ToolLoop(private val llm: Llm, private val model: ModelId, private val tools: List<ToolSpec>, private val maxCalls: Int) {
    suspend fun run(system: String, user: String): String {
        val turns = mutableListOf(Turn.System(system), Turn.User(user))
        repeat(maxCalls) {
            val answer = llm.call(ModelRequest(model, turns.toList(), tools)).turn
            val text = answer.text.orEmpty()
            // After a tool, a text ends the loop even when it comes with another tool call, which is then lost
            if (answer.toolCalls.isEmpty() || (turns.last() is Turn.ToolAnswers && text.isNotEmpty())) return text
            turns += answer
            // One after the other: a quote can only be recorded from a page read before it
            turns += Turn.ToolAnswers(answer.toolCalls.map { answerTo(it) })
        }
        error("$maxCalls appels au modèle sans réponse finale")
    }

    /** What went wrong is told to the model, which can then do something else: a tool never ends the loop. */
    private suspend fun answerTo(call: ToolCall): ToolAnswer {
        val tool = tools.firstOrNull { it.name == call.name }
            ?: return ToolAnswer(call, "Tool with name '${call.name}' not found in the tool registry. Use one of the available tools.", failed = true)
        return try {
            ToolAnswer(call, JsonPrimitive(tool.answer(call.arguments)).toString())
        } catch (e: Exception) {
            // Cancelled: nobody waits for the answer any more, another call to the model would be paid for nothing
            currentCoroutineContext().ensureActive()
            ToolAnswer(call, "Tool with name '${call.name}' failed to execute due to the error: ${e.message ?: e::class.simpleName}!", failed = true)
        }
    }
}
