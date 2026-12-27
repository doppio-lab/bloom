package lab.doppio.bloom.agents.live

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lab.doppio.bloom.agents.Answer
import lab.doppio.bloom.agents.FakeModelServer
import lab.doppio.bloom.agents.LlmEngine
import lab.doppio.bloom.agents.LlmProvider
import lab.doppio.bloom.agents.ModelHttpException
import lab.doppio.bloom.agents.ProviderAnswers
import lab.doppio.bloom.agents.isHardStop
import lab.doppio.bloom.core.model.ReplyIntent
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The two live tests, played against a fake server: a mistake in them must not cost an hour of the model, or money. */
class LiveRehearsalTest {
    private val report = File.createTempFile("live", ".md")
    private val key = "false-key-of-the-rehearsal"

    @AfterTest
    fun clean() { report.delete() }

    private val outputs = mapOf(
        "ReplyClassification" to """{"intent":"INTERESTED","confidence":0.9,"followUpOn":"","referral":"","summary":"Intéressée","suggestedReply":""}""",
        "DemandResearchPlan" to """{"appStoreQueries":["réservation sport"],"webQueries":["API planning"]}""",
        "DemandReply" to """{"understanding":"Une app de réservation.","angle":"La réservation d'abord.","body":"Bonjour, par quelle salle voulez-vous commencer ?","caution":"","referenceKey":""}""",
        "OutreachDraft" to """{"subject":"Crash au paiement","body":"Bonjour Claire, 11 avis sur 30 parlent d'un crash au paiement [F:a1]. Un échange ?","citedFactIds":["a1"],"referenceKey":"","rationale":"angle"}""",
        "AccountDossier" to """{"summary":"Acme recrute.","hypotheses":[],"angle":"Renfort mobile","offer":"FORFAIT","disqualifiers":[]}""",
    )

    /** Answers any agent with something valid. [endless]: the exploration never stops asking for a page. */
    private fun answerTo(provider: LlmProvider, request: JsonObject, endless: Boolean = false): String {
        val text = request.toString()
        val output = outputs.entries.firstOrNull { "TO ${it.key} format" in text || "\"${it.key}\"" in text }
        if (output != null) return ProviderAnswers.text(provider, output.value)
        val home = "https://acme.test/"
        val toolAnswers = Regex(if (provider == LlmProvider.ANTHROPIC) "\"type\":\"tool_result\"" else "\"role\":\"tool\"").findAll(text).count()
        return when {
            endless || toolAnswers == 0 -> ProviderAnswers.readPage(provider, home)
            toolAnswers == 1 -> ProviderAnswers.toolCall(provider, "recordQuote", """{"url":"$home","quote":"Notre application mobile sert 40 000 clients","meaning":"Une app","category":"MOBILE_PROJECT"}""")
            else -> ProviderAnswers.text(provider, "Fini")
        }
    }

    // --- Ollama ---------------------------------------------------------------------------------------

    /** Counts what it reads, and refuses a schema as the real one does for the model of the comparison. */
    private fun ollama(answer: (JsonObject) -> String = { answerTo(LlmProvider.OLLAMA, it) }) = FakeModelServer { request, _ ->
        if ("format" in request) ProviderAnswers.refusal(LlmProvider.OLLAMA, 501, "", "structured output is unavailable")
        else Answer(answer(request).replace("\"prompt_eval_count\":10", "\"prompt_eval_count\":${request.toString().length / 4}"))
    }

    @Test
    fun `la comparaison va au bout avec les deux moteurs et écrit son rapport`() = runBlocking {
        ollama().use { server ->
            val comparison = EngineComparison(server.url, "local-model", report)
            assertEquals(emptyList(), comparison.run())
            for (engine in LlmEngine.entries) {
                val measured = comparison.measures.getValue(engine)
                assertEquals(6, measured.promptTokens.size, "$engine: five tool rounds and the answer")
                assertEquals(InventedInputs.replies.count { it.first == ReplyIntent.INTERESTED }, measured.correctIntents)
                assertEquals(5, measured.quotes)
                assertEquals(emptySet(), measured.failures)
            }
            // The counting never lets the model write, everything else is limited
            assertEquals(setOf("1", "4000"), server.requests.map { it.body.getValue("options").jsonObject.getValue("num_predict").jsonPrimitive.content }.toSet())
            assertTrue(server.requests.all { it.body.getValue("options").jsonObject["num_ctx"]?.jsonPrimitive?.content == "16384" }, "the relay keeps the settings of the engine")
        }
        assertContains(report.readText(), "No threshold passed.")
        assertContains(report.readText(), "- dossier 3, spring: 0 hypotheses kept")
    }

    @Test
    fun `une exécution en échec est comptée et n'arrête pas la comparaison`() = runBlocking {
        ollama { if ("AccountDossier" in it.toString()) ProviderAnswers.text(LlmProvider.OLLAMA, "pas de JSON") else answerTo(LlmProvider.OLLAMA, it) }.use { server ->
            val comparison = EngineComparison(server.url, "local-model", report)
            assertEquals(emptyList(), comparison.run(), "both engines fail: nothing against Spring")
            assertEquals(listOf(3, 3), comparison.measures.values.map { it.failures.size })
        }
    }

    private fun measures(tokens: List<Int?> = listOf(100, 200, 700), correct: Int = 10, quotes: Int = 6, failures: Set<String> = emptySet()) = EngineMeasures().also {
        it.promptTokens = tokens
        it.correctIntents = correct
        it.quotes = quotes
        it.failures += failures
    }

    @Test
    fun `chaque seuil arrête la bascule quand il est dépassé, pas avant`() {
        fun stops(spring: EngineMeasures, koog: EngineMeasures = measures()) = Thresholds.passed(koog, spring).map { it.substringBefore(":") }
        assertEquals(emptyList(), stops(measures(tokens = listOf(100, 200, 750), correct = 9)))
        assertEquals(listOf("input tokens"), stops(measures(tokens = listOf(100, 200, 751))))
        assertEquals(listOf("intents"), stops(measures(correct = 8)))
        assertEquals(listOf("quotes"), stops(measures(quotes = 5)))
        assertEquals(listOf("model calls"), stops(measures(tokens = listOf(100, 200, 300, 400))))
        assertEquals(listOf("failed with Spring only"), stops(measures(failures = setOf("dossier 1", "dossier 2")), koog = measures(failures = setOf("dossier 1"))))
        // A server that counts only what is not in its cache
        for (unreliable in listOf(emptyList(), listOf(100, null, 700), listOf(100, 40, 50))) assertEquals(listOf("input tokens"), stops(measures(tokens = unreliable)), "$unreliable")
    }

    @Test
    fun `chaque réponse d'essai atteint le modèle`() {
        assertEquals(12, InventedInputs.replies.size)
        assertEquals(ReplyIntent.entries.toSet(), InventedInputs.replies.map { it.first }.toSet())
        for ((intent, body) in InventedInputs.replies) assertFalse(isHardStop(body), "$intent")
    }

    // --- Anthropic ------------------------------------------------------------------------------------

    @Test
    fun `l'essai payant passe en huit appels sur un serveur obéissant, sans écrire la clé`() = runBlocking {
        FakeModelServer { request, _ -> Answer(answerTo(LlmProvider.ANTHROPIC, request)) }.use { server ->
            PaidAnthropicRun(server.url, key, report).run()
            assertEquals(List(2) { "claude-haiku-4-5" } + List(6) { "claude-sonnet-5" }, server.requests.map { it.body.getValue("model").jsonPrimitive.content })
            assertTrue(server.requests.all { it.headers["authorization"] == "Bearer $key" })
        }
        val text = report.readText()
        assertContains(text, "# Anthropic through Spring AI: PASSED")
        // 8 calls of 10 and 5 tokens: 2 at the prices of Haiku, 6 at those of Sonnet
        assertContains(text, "8 calls, 14 at most. Cost at the prices of 2026-12-26, before taxes: $0.0005.")
        assertFalse(key in text)
    }

    @Test
    fun `une exploration sans fin s'arrête à neuf appels, et l'essai payant échoue`() = runBlocking {
        FakeModelServer { request, _ -> Answer(answerTo(LlmProvider.ANTHROPIC, request, endless = true)) }.use { server ->
            assertFailsWith<IllegalStateException> { PaidAnthropicRun(server.url, key, report).run() }
            assertEquals(4 + 9, server.requests.size)
        }
        assertContains(report.readText(), "FAILED")
    }

    @Test
    fun `un premier refus, une réponse illisible ou coupée arrêtent l'essai payant au premier appel`() = runBlocking {
        val refused = ProviderAnswers.refusal(LlmProvider.ANTHROPIC, 401, "authentication_error", "invalid x-api-key")
        FakeModelServer(refused).use { server ->
            assertFailsWith<ModelHttpException> { PaidAnthropicRun(server.url, key, report).run() }
            assertEquals(1, server.requests.size)
        }
        // No repair: it would be a second call
        FakeModelServer(Answer(ProviderAnswers.text(LlmProvider.ANTHROPIC, "pas de JSON"))).use { server ->
            assertFailsWith<CallRefused> { PaidAnthropicRun(server.url, key, report).run() }
            assertEquals(1, server.requests.size)
        }
        FakeModelServer(Answer(ProviderAnswers.text(LlmProvider.ANTHROPIC, outputs.getValue("ReplyClassification"), cut = true))).use { server ->
            assertFailsWith<IllegalStateException> { PaidAnthropicRun(server.url, key, report).run() }
            assertEquals(1, server.requests.size)
        }
    }
}
