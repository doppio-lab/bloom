package lab.doppio.bloom.agents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KoogModelCallTest : ModelCallTest(LlmEngine.KOOG)
class SpringModelCallTest : ModelCallTest(LlmEngine.SPRING)

/** What comes out of a model call that does not go well: a cancellation stays one, an error is an ordinary exception that quotes nothing. */
@Timeout(60)
abstract class ModelCallTest(private val engine: LlmEngine) {
    private fun httpLlm(provider: LlmProvider, url: String, timeoutMs: Long? = null): Llm = httpLlm(provider, url, timeoutMs, engine)

    private val runs = FakeAgentRunRepository()
    private val tracker = RunTracker(runs, clock = fixedClock)
    private val secret = "SECRET-DU-PROSPECT"

    /** Seconds after which a silent server answers all the same: a client that ignores the stop then fails the test instead of hanging it. */
    private val late = 10L

    /** The two ways Bloom calls a model. */
    private val uses: Map<String, suspend (Llm) -> Any> = mapOf(
        "structured" to { it.askFor<ResearchAgent.DossierOutput>("Consigne", "Question") },
        "tool loop" to { ToolLoop(it, it.research, metricsTools().specs, 7).run("Consigne", "Question") },
    )

    /** Starts [block], cancels it once [started] and returns what it threw. */
    private fun cancelled(started: CompletableDeferred<Unit>, block: suspend () -> Any): Throwable? = runBlocking(Dispatchers.Default) {
        withTimeout(20_000) {
            val job = async { runCatching { block() }.exceptionOrNull() }
            started.await()
            job.cancel()
            // The result of a cancelled async is its cancellation, so the exception is read from inside
            runCatching { job.await() }.fold({ it }, { it })
        }
    }

    // --- Cancellation ---------------------------------------------------------------------------------

    @Test
    fun `annuler pendant un appel au modèle donne une annulation, pour chaque fournisseur`() {
        for (provider in LlmProvider.entries) for ((name, use) in uses) {
            val arrived = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            FakeModelServer("{}", status = { arrived.complete(Unit); release.await(late, SECONDS); 200 }).use { server ->
                var thrown: Throwable? = null
                try {
                    cancelled(arrived) { runCatching { use(httpLlm(provider, server.url)) }.onFailure { thrown = it } }
                } finally {
                    release.countDown()
                }
                assertIs<CancellationException>(thrown, "$provider, $name")
            }
        }
    }

    @Test
    fun `annuler pendant un outil arrête la boucle, sans autre appel au modèle`() {
        val inTool = CompletableDeferred<Unit>()
        val script = ScriptedModel(ask("wait", "{}"), Reply("Fini"))
        val tool = ToolSpec.withoutArguments("wait", "Attend") { inTool.complete(Unit); awaitCancellation() }
        var thrown: Throwable? = null

        cancelled(inTool) { runCatching { ToolLoop(scriptedLlm(script), ModelId(MAIN_MODEL), listOf(tool), 7).run("Consigne", "Question") }.onFailure { thrown = it } }

        assertIs<CancellationException>(thrown)
        assertEquals(1, script.calls.size)
    }

    /** A CancellationException would look like a shutdown to the callers. */
    @Test
    fun `un outil dont le délai propre expire est une panne de l'outil, pas une annulation`() = runTest {
        val script = ScriptedModel(ask("slow", "{}"), Reply("Fini"))
        val tool = ToolSpec.withoutArguments("slow", "Trop lent") { withTimeout(10) { awaitCancellation() } }

        assertEquals("Fini", ToolLoop(scriptedLlm(script), ModelId(MAIN_MODEL), listOf(tool), 7).run("Consigne", "Question"))

        assertContains(script.calls[1].lastResults.single().text, "Tool with name 'slow' failed to execute due to the error")
    }

    // --- Errors ---------------------------------------------------------------------------------------

    /** Runs [use] as an agent does and returns the error it threw. */
    private suspend fun failure(llm: Llm, use: suspend (Llm) -> Any): Exception {
        val error = assertFailsWith<Exception> { tracker.track("writer", 1, llm.research) { use(llm) } }
        assertFalse(error is CancellationException, "$error")
        assertEquals(error.message, runs.runs.last().error)
        return error
    }

    @Test
    fun `un délai dépassé est une erreur ordinaire`() = runBlocking {
        for (provider in LlmProvider.entries) for ((name, use) in uses) {
            val release = CountDownLatch(1)
            FakeModelServer("{}", status = { release.await(late, SECONDS); 200 }).use { server ->
                try {
                    val error = failure(httpLlm(provider, server.url, timeoutMs = 300), use)
                    assertIs<ModelTimeoutException>(error, "$provider, $name")
                    assertEquals("Timeout (${provider.name.lowercase()})", error.message)
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test
    fun `un serveur absent ou une connexion coupée est une erreur de réseau`() = runBlocking {
        for (provider in LlmProvider.entries) for ((name, use) in uses) {
            val absent = FakeModelServer("{}").let { it.close(); it.url }
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { socket ->
                // Reads a little, then hangs up without an answer
                thread(isDaemon = true) {
                    try {
                        while (true) socket.accept().use { it.getInputStream().read() }
                    } catch (_: IOException) {
                        // Closed at the end of the test
                    }
                }
                for (url in listOf(absent, "http://127.0.0.1:${socket.localPort}")) {
                    val error = failure(httpLlm(provider, url), use)
                    assertIs<ModelNetworkException>(error, "$provider, $name, $url")
                    assertEquals("Network failure (${provider.name.lowercase()})", error.message)
                }
            }
        }
    }

    @Test
    fun `un refus du fournisseur garde son statut et son type d'erreur, jamais son texte`() = runBlocking {
        val body = """{"type":"error","error":{"type":"invalid_request_error","message":"$secret"}}"""
        for (provider in LlmProvider.entries) for ((name, use) in uses) LoggedLines().use { logged ->
            FakeModelServer(body, status = { 400 }).use { server ->
                val error = failure(httpLlm(provider, server.url), use)
                assertEquals("HTTP 400 (${provider.name.lowercase()})", error.message, name)
                assertFalse(secret in error.stackTraceToString(), "$provider, $name")
            }
            assertFalse(secret in logged.text, logged.text)
            assertContains(logged.text, "invalid_request_error")
        }
    }

    @Test
    fun `une réponse illisible n'est citée nulle part`() = runBlocking {
        val cases: List<Pair<String, (LlmProvider) -> String>> = listOf(
            "not the provider's JSON" to { _ -> """{"$secret":""" },
            "no usage of ours" to { _ -> """{"$secret":true}""" },
        )
        for (provider in LlmProvider.entries) for ((name, use) in uses) for ((label, answer) in cases) LoggedLines().use { logged ->
            FakeModelServer(answer(provider)).use { server ->
                val error = failure(httpLlm(provider, server.url), use)
                assertIs<ModelAnswerException>(error, "$provider, $name, $label")
                assertFalse(secret in error.stackTraceToString(), "$provider, $name, $label")
            }
            assertFalse(secret in logged.text, logged.text)
        }
    }

    @Test
    fun `un texte que la réparation ne sauve pas n'est cité nulle part`() = runBlocking {
        LoggedLines().use { logged ->
            val error = failure(scriptedLlm(ScriptedModel(Reply("Bonjour, $secret")))) { uses.getValue("structured")(it) }
            assertEquals("Empty or unreadable answer (scripted)", error.message)
            assertFalse(secret in error.stackTraceToString())
            assertFalse(secret in logged.text, logged.text)
        }
    }

    /** The research logs the error it goes on after, with its stack trace: the longest way to the log. */
    @Test
    fun `l'exploration refusée par le fournisseur ne cite pas sa réponse`() = runBlocking {
        LoggedLines().use { logged ->
            FakeModelServer("""{"error":{"type":"overloaded_error","message":"$secret"}}""", status = { 529 }).use { server ->
                ResearchRun(ScriptedModel(), runs = runs, llm = httpLlm(LlmProvider.ANTHROPIC, server.url)).start()
            }
            assertEquals("HTTP 529 (anthropic)", runs.runs.single().error)
            assertContains(logged.text, "Exploration du site échouée pour Acme")
            assertFalse(secret in logged.text, logged.text)
        }
    }

    /** The code of an error is chosen by the server, and a compatible one can put a sentence there. */
    @Test
    fun `un type d'erreur en texte libre n'arrive pas dans le journal`() = runBlocking {
        for (provider in LlmProvider.entries) LoggedLines().use { logged ->
            FakeModelServer("""{"type":"error","error":{"type":"refus pour $secret","message":"non"}}""", status = { 429 }).use { server ->
                assertEquals("HTTP 429 (${provider.name.lowercase()})", failure(httpLlm(provider, server.url), uses.getValue("structured")).message)
            }
            assertFalse(secret in logged.text, logged.text)
            assertContains(logged.text, "non indiqué")
        }
    }

    @Test
    fun `un serveur qui s'arrête pendant l'exploration laisse une exécution en échec, avec ses tokens`() = runBlocking {
        for (provider in LlmProvider.entries) {
            val runs = FakeAgentRunRepository()
            FakeModelServer(Answer(ProviderAnswers.readPage(provider, HOME)), Answer(dropped = true)).use { server ->
                ResearchRun(ScriptedModel(), runs = runs, llm = httpLlm(provider, server.url)).start()
                assertEquals(2, server.requests.size, "$provider: a failed call is not sent again")
            }
            val run = runs.runs.single()
            assertEquals(listOf("research-explore", false, "Network failure (${provider.name.lowercase()})", 10, 5), listOf(run.agent, run.success, run.error, run.inTok, run.outTok))
        }
    }

    // --- What Bloom says about a call ------------------------------------------------------------------

    @Test
    fun `une réponse coupée à la limite de tokens est signalée avec l'agent et le modèle, et reste utilisée`() = runTest {
        LoggedLines().use { logged ->
            val llm = fakeLlm { ModelReply(Turn.Assistant("La note, cou"), StopReason.TRUNCATED, 10, 5) }
            val memo = tracker.track("weekly-coach", null, llm.writer) { ToolLoop(llm, llm.writer, emptyList(), 7).run("Consigne", "Question") }
            assertEquals("La note, cou", memo)
            assertContains(logged.text, "WARN")
            assertContains(logged.text, "weekly-coach")
            assertContains(logged.text, "test-model")
        }
    }

    @Test
    fun `la raison de l'arrêt est lue chez les fournisseurs dont Koog la donne`() = runBlocking {
        val cut = mapOf(
            LlmProvider.ANTHROPIC to ProviderAnswers.text(LlmProvider.ANTHROPIC, "cou").replace("end_turn", "max_tokens"),
            LlmProvider.OPENAI to ProviderAnswers.text(LlmProvider.OPENAI, "cou").replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"length\""),
        )
        for ((provider, answer) in cut) FakeModelServer(answer, ProviderAnswers.text(provider, "fini"), ProviderAnswers.readPage(provider, HOME)).use { server ->
            val llm = httpLlm(provider, server.url)
            val stops = List(3) { llm.call(ModelRequest(llm.research, listOf(Turn.User("Question")))).stop }
            assertEquals(listOf(StopReason.TRUNCATED, StopReason.END, StopReason.TOOL_CALLS), stops, "$provider")
        }
    }

    @Test
    fun `un appel sans compte de tokens vaut zéro et est signalé`() = runBlocking {
        val answer = ProviderAnswers.text(LlmProvider.OPENAI, "Fini").replace(Regex(",\"usage\":\\{[^}]*\\}"), "")
        assertFalse("usage" in answer)
        LoggedLines().use { logged ->
            FakeModelServer(answer).use { server ->
                val reply = httpLlm(LlmProvider.OPENAI, server.url).let { it.call(ModelRequest(it.research, listOf(Turn.User("Question")))) }
                assertEquals(0 to 0, reply.inputTokens to reply.outputTokens)
            }
            assertContains(logged.text, "tokens")
            assertContains(logged.text, "gpt-test")
        }
    }

    @Test
    fun `le texte qui accompagne un appel d'outil est renvoyé au fournisseur avec l'appel`() = runBlocking {
        val said = "Je lis la page suivante."
        val withText = mapOf(
            LlmProvider.ANTHROPIC to ("{\"type\":\"tool_use\"" to "{\"type\":\"text\",\"text\":\"$said\"},{\"type\":\"tool_use\""),
            LlmProvider.OLLAMA to ("\"content\":\"\"" to "\"content\":\"$said\""),
            LlmProvider.OPENAI to ("\"content\":null" to "\"content\":\"$said\""),
        )
        for ((provider, change) in withText) {
            val plain = ProviderAnswers.readPage(provider, HOME)
            val spoken = plain.replace(change.first, change.second)
            FakeModelServer(plain, spoken, ProviderAnswers.text(provider, "Fini")).use { server ->
                val llm = httpLlm(provider, server.url)
                assertEquals("Fini", ToolLoop(llm, llm.research, siteTools().specs, 9).run("Consigne", "Question"), "$provider")
                val sentBack = server.requests[2].body.getValue("messages").jsonArray.last { "assistant" in it.jsonObject.getValue("role").toString() }.toString()
                assertContains(sentBack, said)
                assertContains(sentBack, "readPage")
            }
        }
    }

    // --- What the model is told about its tools ---------------------------------------------------------

    @Test
    fun `un appel d'outil impossible dit au modèle quoi envoyer`() = runTest {
        suspend fun answerTo(call: AskedTool): String {
            val script = ScriptedModel(Reply(tools = listOf(call)), Reply("Fini"))
            ToolLoop(scriptedLlm(script), ModelId(MAIN_MODEL), metricsTools().specs + siteTools().specs, 7).run("Consigne", "Question")
            return script.calls[1].lastResults.single().text
        }
        val failed = "failed to execute due to the error: invalid arguments. Expected:"
        for (arguments in listOf("{}", "{url", "", """{"url":null}""", """{"url":["a"]}""")) {
            assertEquals("Tool with name 'readPage' $failed url (string)!", answerTo(AskedTool("readPage", arguments)), arguments)
        }
        assertEquals("Tool with name 'countEvents' $failed type (string), days (integer)!", answerTo(AskedTool("countEvents", """{"type":"EMAIL_SENT","days":"une semaine"}""")))
        assertEquals("Tool with name 'readMind' not found in the tool registry. Use one of the available tools.", answerTo(AskedTool("readMind", "{}")))
    }

    // --- Which schema -----------------------------------------------------------------------------------

    /** The repair describes the schema the server was given, and that one depends on the provider. */
    @Test
    fun `la réparation décrit le schéma envoyé au fournisseur`() = runBlocking {
        for (provider in LlmProvider.entries) FakeModelServer(ProviderAnswers.text(provider, "pas du JSON"), ProviderAnswers.text(provider, "{}")).use { server ->
            httpLlm(provider, server.url).askFor<DemandResearchAgent.PlanOutput>("Consigne", "Question")
            val repair = server.requests[1].body
            val everyFieldRequired = "\\\"required\\\": [\\n" in (repair["system"] ?: repair.getValue("messages")).toString()
            assertEquals(provider != LlmProvider.OLLAMA, everyFieldRequired, "$provider")
        }
    }
}
