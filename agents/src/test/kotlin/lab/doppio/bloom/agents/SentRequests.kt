package lab.doppio.bloom.agents

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.WebPage
import lab.doppio.bloom.core.port.WebPages
import java.io.IOException
import kotlin.test.assertEquals

private val pretty = Json { prettyPrint = true }

/** As the golden files are written: the order of the fields shows. */
fun JsonElement.goldenText() = pretty.encodeToString(JsonElement.serializer(), this) + "\n"

/** What [provider] really receives from the agents, read over HTTP on this machine. [llm]: the client under test, given the address. */
class SentRequests(private val provider: LlmProvider, private val llm: (url: String) -> Llm) {
    /** Where each provider expects the schema of the answer. */
    private val schemaKey = when (provider) {
        LlmProvider.ANTHROPIC -> "output_config"
        LlmProvider.OLLAMA -> "format"
        LlmProvider.OPENAI -> "response_format"
    }

    /** The schema of each structured output, by its name. */
    suspend fun schemas(): Map<String, JsonElement> = structuredOutputs.mapValues { (_, ask) ->
        FakeModelServer(ProviderAnswers.text(provider, "{}")).use { server ->
            // "{}" is not a valid answer to most of them: only the first request matters
            val unused = runCatching { ask(llm(server.url)) }
            server.requests.first().body.getValue(schemaKey)
        }
    }

    suspend fun tools(): JsonArray = FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { server ->
        ResearchRun(ScriptedModel(), llm = llm(server.url)).start()
        CoachRun(ScriptedModel(), llm = llm(server.url)).start()
        JsonArray(server.requests.flatMap { it.body.getValue("tools").jsonArray }).also { assertEquals(7, it.size) }
    }

    /** Address, key and settings of a request: the messages, the schema and the tools have their own records. */
    suspend fun settings(vararg otherHeaders: String): String {
        val request = FakeModelServer(ProviderAnswers.text(provider, "{}")).use { server ->
            llm(server.url).askFor<DemandResearchAgent.PlanOutput>("Consigne", "Question")
            server.requests.single()
        }
        val headers = request.headers.filterKeys { it in setOf("authorization", "x-api-key", "anthropic-version", *otherHeaders) }.toSortedMap()
        val settings = JsonObject(request.body.filterKeys { it != "messages" && it != "system" && it != schemaKey })
        return "${request.path}\n" + headers.map { (k, v) -> "$k: $v\n" }.joinToString("") + settings.goldenText()
    }

    /** What goes back after a tool that worked and one that failed, and the reasoning only where the provider wants it. */
    suspend fun conversation(): JsonArray {
        val answers = arrayOf(ProviderAnswers.readPage(provider, HOME), ProviderAnswers.readPage(provider, "https://acme.fr/panne"), ProviderAnswers.text(provider, "Fini"))
        val pages = FakeWebPages(mapOf(HOME to HOME_TEXT))
        val web = object : WebPages by pages {
            override suspend fun read(accountId: AccountId, url: String, maxChars: Int): WebPage? =
                if (url.endsWith("panne")) throw IOException("site en panne") else pages.read(accountId, url, maxChars)
        }
        val messages = FakeModelServer(*answers).use { server ->
            ResearchRun(ScriptedModel(), web = web, llm = llm(server.url)).start()
            server.requests[2].body.getValue("messages").jsonArray
        }
        // The system prompt and the task are pinned by other tests
        val firstAnswer = messages.indexOfFirst { "assistant" in (it as JsonObject).getValue("role").toString() }
        return JsonArray(messages.drop(firstAnswer))
    }
}
