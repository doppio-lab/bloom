package lab.doppio.bloom.agents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * What a provider receives through Spring AI, and how many times. A model must read what it read with Koog: the schemas
 * and the tools are compared with Koog's records. The rest differs as the migration design says: it has its own records,
 * in golden/spring. What comes out of a failed call is in [ModelCallTest], for the two libraries.
 */
@Timeout(60)
abstract class SpringWireTest(protected val provider: LlmProvider) {
    private val name = provider.name.lowercase()
    private val sent = SentRequests(provider, ::llm)
    private fun llm(url: String) = httpLlm(provider, url, engine = LlmEngine.SPRING)
    private fun recordedByKoog(file: String): JsonElement = Json.parseToJsonElement(javaClass.getResource("/golden/$file")!!.readText())

    protected suspend fun Llm.plainCall() = call(ModelRequest(research, listOf(Turn.User("Question"))))

    // --- What is sent ---------------------------------------------------------------------------------

    @Test
    fun `l'adresse, la clé et les réglages sont ceux enregistrés, sans température`() = runBlocking {
        Golden.check(mapOf("spring/request-$name.txt" to sent.settings("x-stainless-timeout")))
    }

    @Test
    fun `une adresse avec une barre finale mène au même endroit`() = runBlocking {
        FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { server ->
            llm(server.url).plainCall()
            llm(server.url + "/").plainCall()
            assertEquals(server.requests[0].path, server.requests[1].path)
        }
    }

    @Test
    fun `les modèles sont ceux de Koog`() {
        val config = httpConfig(provider, "http://127.0.0.1:9")
        fun models(llm: Llm) = listOf(llm.research, llm.writer, llm.fast).map { it.value }
        assertEquals(models(koogLlm(config)), models(springLlm(config)))
        assertEquals(listOf("main", "main", "small"), models(springLlm(config.copy(model = "main", fastModel = "small"))))
    }

    /** The schema alone, without the envelope of the provider. */
    private fun schemaIn(sent: JsonElement): JsonElement = when (provider) {
        LlmProvider.ANTHROPIC -> sent.jsonObject.getValue("format").jsonObject.getValue("schema")
        LlmProvider.OLLAMA -> sent
        LlmProvider.OPENAI -> sent.jsonObject.getValue("json_schema").jsonObject.getValue("schema")
    }

    @Test
    fun `chaque sortie structurée a le même schéma qu'avec Koog, dans le même ordre`() = runBlocking {
        for ((output, schema) in sent.schemas()) {
            assertEquals(schemaIn(recordedByKoog("schema-$name-$output.json")).goldenText(), schemaIn(schema).goldenText(), output)
        }
    }

    /** What a model reads about each tool: its name, its description, its arguments and their order. An empty list of required arguments says nothing. */
    private fun toolsIn(sent: JsonElement) = sent.jsonArray.map { tool ->
        val described = tool.jsonObject["function"]?.jsonObject ?: tool.jsonObject
        val parameters = described.getValue(if (provider == LlmProvider.ANTHROPIC) "input_schema" else "parameters").jsonObject
        listOf(described["name"], described["description"], JsonObject(parameters.filterValues { it != JsonArray(emptyList()) }), parameters.getValue("properties").jsonObject.keys.toList())
    }

    @Test
    fun `les 7 outils ont les mêmes noms, descriptions et arguments qu'avec Koog`() = runBlocking {
        assertEquals(toolsIn(recordedByKoog("tools-$name.json")), toolsIn(sent.tools()))
    }

    @Test
    fun `la conversation renvoyée après deux outils, dont un en panne, est celle enregistrée`() = runBlocking {
        Golden.check(mapOf("spring/conversation-$name.json" to sent.conversation().goldenText()))
    }

    @Test
    fun `la raison de l'arrêt est lue`() = runBlocking {
        FakeModelServer(ProviderAnswers.text(provider, "cou", cut = true), ProviderAnswers.text(provider, "fini"), ProviderAnswers.readPage(provider, HOME)).use { server ->
            val llm = llm(server.url)
            assertEquals(listOf(StopReason.TRUNCATED, StopReason.END, StopReason.TOOL_CALLS), List(3) { llm.plainCall().stop })
        }
    }

    // --- How many times -------------------------------------------------------------------------------

    /** Without a word, OkHttp sends the request again on a 408 and on a 503 that says "now". */
    @Test
    fun `un refus ne provoque aucun nouvel envoi`() = runBlocking {
        for (status in listOf(400, 408, 409, 429, 500, 503, 529)) for (headers in listOf(emptyMap(), mapOf("Retry-After" to "0"))) {
            FakeModelServer(ProviderAnswers.refusal(provider, status, "some_error", "non").copy(headers = headers)).use { server ->
                assertEquals(status, assertFailsWith<ModelHttpException> { llm(server.url).plainCall() }.status)
                assertEquals(1, server.requests.size, "$status $headers")
            }
        }
    }

    /** OkHttp follows it with the same body: the request would go to an address nobody chose. */
    @Test
    fun `une redirection n'est pas suivie`() = runBlocking {
        FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { elsewhere ->
            FakeModelServer(Answer("{}", status = 307, headers = mapOf("Location" to elsewhere.url + "/v1/messages"))).use { server ->
                assertFailsWith<ModelException> { llm(server.url).plainCall() }
                assertEquals(1 to 0, server.requests.size to elsewhere.requests.size)
            }
        }
    }

    /** OkHttp sends the request again by itself when the connection it kept is closed. The SDKs keep none, see [springLlm]. */
    @Test
    fun `une connexion coupée après une première réponse ne provoque aucun nouvel envoi`() = runBlocking {
        FakeModelServer(Answer(ProviderAnswers.text(provider, "Fini")), Answer(dropped = true)).use { server ->
            val llm = llm(server.url)
            llm.plainCall()
            assertFailsWith<ModelNetworkException> { llm.plainCall() }
            assertEquals(2, server.requests.size)
            if (provider != LlmProvider.OLLAMA) assertNotEquals(server.requests[0].connection, server.requests[1].connection)
        }
    }

    @Test
    fun `un délai dépassé ne provoque aucun nouvel envoi`() = runBlocking {
        FakeModelServer(Answer(ProviderAnswers.text(provider, "Fini"), delayMs = 5_000)).use { server ->
            assertFailsWith<ModelTimeoutException> { httpLlm(provider, server.url, timeoutMs = 400, engine = LlmEngine.SPRING).plainCall() }
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun `un schéma refusé par un 501 est décrit dans le prompt, et ce choix est retenu`() = runBlocking {
        val refused = ProviderAnswers.refusal(provider, 501, "not_implemented", "no schema")
        FakeModelServer(refused, Answer(ProviderAnswers.text(provider, "{}"))).use { server ->
            val llm = llm(server.url)
            repeat(2) { llm.askFor<DemandResearchAgent.PlanOutput>("Consigne", "Question") }
            val described = server.requests.map { "NEXT MESSAGE OUTPUT FORMAT" in it.body.getValue("messages").toString() }
            assertEquals(listOf(false, true, true), described)
            assertEquals(listOf(true, false, false), server.requests.map { it.body.keys.any { key -> key in setOf("output_config", "format", "response_format") } })
        }
    }

    @Test
    fun `annuler rend la main tout de suite`() = runBlocking(Dispatchers.Default) {
        FakeModelServer(Answer(ProviderAnswers.text(provider, "Fini"), delayMs = 5_000)).use { server ->
            var thrown: Throwable? = null
            val job = async { runCatching { llm(server.url).plainCall() }.onFailure { thrown = it } }
            while (server.requests.isEmpty()) delay(10)
            val elapsed = measureTime { job.cancel(); job.join() }
            assertIs<CancellationException>(thrown)
            assertTrue(elapsed < 1.seconds, "$elapsed")
        }
    }

    // --- Tokens ---------------------------------------------------------------------------------------

    @Test
    fun `les tokens de la réponse sont comptés, et leur absence signalée`() = runBlocking {
        LoggedLines().use { logged ->
            FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { server ->
                assertEquals(10 to 5, llm(server.url).plainCall().let { it.inputTokens to it.outputTokens })
            }
            assertFalse("tokens" in logged.text, logged.text)
        }
    }
}

class AnthropicSpringWireTest : SpringWireTest(LlmProvider.ANTHROPIC) {
    /** Spring AI drops the count of an answer without content: the run is told to escape the budget, not hidden. */
    @Test
    fun `une réponse sans contenu est une erreur, et ses tokens perdus sont signalés`() = runBlocking {
        LoggedLines().use { logged ->
            val empty = ProviderAnswers.text(provider, "").replace(Regex("\"content\":\\[[^]]*]"), "\"content\":[]")
            assertTrue("\"content\":[]" in empty)
            FakeModelServer(empty).use { server -> assertFailsWith<ModelAnswerException> { httpLlm(provider, server.url, engine = LlmEngine.SPRING).plainCall() } }
            assertContains(logged.text, "il échappe au budget du jour")
        }
    }
}

class OllamaSpringWireTest : SpringWireTest(LlmProvider.OLLAMA) {
    @Test
    fun `une réponse sans compte de tokens vaut zéro et est signalée`() = runBlocking {
        LoggedLines().use { logged ->
            val answer = ProviderAnswers.text(provider, "Fini").replace(Regex(",\"prompt_eval_count\".*}"), "}")
            assertFalse("eval_count" in answer)
            FakeModelServer(answer).use { server ->
                assertEquals(0 to 0, httpLlm(provider, server.url, engine = LlmEngine.SPRING).plainCall().let { it.inputTokens to it.outputTokens })
            }
            assertContains(logged.text, "il échappe au budget du jour")
        }
    }
}

class OpenAiSpringWireTest : SpringWireTest(LlmProvider.OPENAI) {
    @Test
    fun `sans clé configurée, celle de l'environnement n'est pas envoyée`() = runBlocking {
        FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { server ->
            springLlm(httpConfig(provider, server.url).copy(apiKey = null)).plainCall()
            assertEquals("Bearer not-needed", server.requests.single().headers["authorization"])
        }
    }
}
