package lab.doppio.bloom.agents

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.ReplyIntent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Some local servers cannot constrain the output to a schema (Ollama answers 501 for a model served by its MLX
 * runner). The structured agents then describe the format in the prompt instead of failing.
 */
class StructuredOutputFallbackTest {
    private val mlxModel = ModelId("mlx-model")

    /** Refuses with [status] every request that carries a schema, gives [answers] to the others, the last one repeated. */
    private class SchemaRefusingClient(private val status: Int, private vararg val answers: String) : ModelClient {
        /** One entry per call: true when the request asked the server for a schema. */
        val withSchema = mutableListOf<Boolean>()

        override suspend fun call(request: ModelRequest): ModelReply {
            withSchema += request.schema != null
            if (request.schema != null) throw ModelHttpException(status, "ollama")
            val answer = answers[minOf(withSchema.count { !it }, answers.size) - 1]
            return ModelReply(Turn.Assistant(answer), StopReason.END, inputTokens = 10, outputTokens = 5)
        }
    }

    private val interested = """{"intent":"INTERESTED","confidence":0.9,"followUpOn":"","referral":"","summary":"Intéressée","suggestedReply":""}"""
    private val runs = FakeAgentRunRepository()

    private fun classifier(client: ModelClient) =
        ReplyClassifierAgent(Llm("ollama", client, research = mlxModel, fast = mlxModel), RunTracker(runs, clock = fixedClock), fixedClock)

    @Test
    fun `un serveur qui refuse le schéma reçoit le format dans le prompt et la réponse est lue`() = runTest {
        val client = SchemaRefusingClient(501, interested)

        val result = classifier(client).classify("Re: votre message", "Oui, parlons-en.", accountId = 1)

        assertEquals(ReplyIntent.INTERESTED, result.intent)
        assertEquals(listOf(true, false), client.withSchema, "one refused call with a schema, then the same call without")
        val run = runs.runs.single()
        assertEquals(true, run.success, "the refused attempt is not a failed run")
        assertEquals(10 to 5, run.inTok to run.outTok)
    }

    @Test
    fun `le refus est retenu, les appels suivants ne redemandent pas de schéma`() = runTest {
        val client = SchemaRefusingClient(501, interested)
        val agent = classifier(client)

        agent.classify("Re: votre message", "Oui, parlons-en.", accountId = 1)
        agent.classify("Re: votre message", "Toujours partante.", accountId = 1)

        assertEquals(listOf(true, false, false), client.withSchema)
    }

    /** With Koog the repair asked for the schema again, met the same 501 and failed the run. */
    @Test
    fun `après un refus, la réparation ne redemande pas de schéma non plus`() = runTest {
        val client = SchemaRefusingClient(501, "Elle est intéressée.", interested)

        val result = classifier(client).classify("Re: votre message", "Oui, parlons-en.", accountId = 1)

        assertEquals(ReplyIntent.INTERESTED, result.intent)
        assertEquals(listOf(true, false, false), client.withSchema)
    }

    @Test
    fun `une autre erreur du serveur n'est pas rejouée`() = runTest {
        val client = SchemaRefusingClient(500, interested)

        assertFailsWith<ModelHttpException> { classifier(client).classify("Re: votre message", "Oui, parlons-en.", accountId = 1) }

        assertEquals(listOf(true), client.withSchema)
        assertEquals("HTTP 500 (ollama)", runs.runs.single().error)
    }
}
