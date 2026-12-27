package lab.doppio.bloom.agents

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.WebPage
import lab.doppio.bloom.core.port.WebPages
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What each provider really receives, recorded over HTTP on this machine before the LLM library changes. The order of
 * the fields is part of the record: a model writes them in the order of the schema.
 */
class ProviderRequestFreezeTest {
    private val pretty = Json { prettyPrint = true }
    private fun JsonElement.text() = pretty.encodeToString(JsonElement.serializer(), this) + "\n"
    private fun name(provider: LlmProvider) = provider.name.lowercase()

    /** Where each provider expects the schema of the answer. */
    private fun schemaKey(provider: LlmProvider) = when (provider) {
        LlmProvider.ANTHROPIC -> "output_config"
        LlmProvider.OLLAMA -> "format"
        LlmProvider.OPENAI -> "response_format"
    }

    @Test
    fun `les schémas envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { provider ->
        structuredOutputs.entries.associate { (output, ask) ->
            FakeModelServer(ProviderAnswers.text(provider, "{}")).use { server ->
                // "{}" is not a valid answer to most of them: only the first request matters
                val unused = runCatching { ask(httpLlm(provider, server.url)) }
                "schema-${name(provider)}-$output.json" to server.requests.first().body.getValue(schemaKey(provider)).text()
            }
        }
    }

    @Test
    fun `les 7 outils envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { provider ->
        val tools = FakeModelServer(ProviderAnswers.text(provider, "Fini")).use { server ->
            val llm = httpLlm(provider, server.url)
            ResearchRun(ScriptedModel(), llm = llm).start()
            CoachRun(ScriptedModel(), llm = llm).start()
            server.requests.flatMap { it.body.getValue("tools").jsonArray }
        }
        assertEquals(7, tools.size)
        mapOf("tools-${name(provider)}.json" to JsonArray(tools).text())
    }

    /** Address, key and settings of a request: the messages, the schema and the tools have their own records. */
    @Test
    fun `l'adresse, la clé et les réglages envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { provider ->
        val request = FakeModelServer(ProviderAnswers.text(provider, "{}")).use { server ->
            httpLlm(provider, server.url).askFor<DemandResearchAgent.PlanOutput>("Consigne", "Question")
            server.requests.single()
        }
        val headers = request.headers.filterKeys { it in setOf("authorization", "x-api-key", "anthropic-version") }.toSortedMap()
        val settings = JsonObject(request.body.filterKeys { it != "messages" && it != "system" && it != schemaKey(provider) })
        mapOf("request-${name(provider)}.txt" to "${request.path}\n" + headers.map { (k, v) -> "$k: $v\n" }.joinToString("") + settings.text())
    }

    /** What goes back after a tool that worked and one that failed, and the reasoning only where the provider wants it. */
    @Test
    fun `la conversation renvoyée après deux outils, dont un en panne, est celle enregistrée`() = recorded { provider ->
        val answers = arrayOf(ProviderAnswers.readPage(provider, HOME), ProviderAnswers.readPage(provider, "https://acme.fr/panne"), ProviderAnswers.text(provider, "Fini"))
        val pages = FakeWebPages(mapOf(HOME to HOME_TEXT))
        val web = object : WebPages by pages {
            override suspend fun read(accountId: AccountId, url: String, maxChars: Int): WebPage? =
                if (url.endsWith("panne")) throw IOException("site en panne") else pages.read(accountId, url, maxChars)
        }
        val messages = FakeModelServer(*answers).use { server ->
            ResearchRun(ScriptedModel(), web = web, llm = httpLlm(provider, server.url)).start()
            server.requests[2].body.getValue("messages").jsonArray
        }
        // The system prompt and the task are pinned by other tests
        val firstAnswer = messages.indexOfFirst { "assistant" in (it as JsonObject).getValue("role").toString() }
        mapOf("conversation-${name(provider)}.json" to JsonArray(messages.drop(firstAnswer)).text())
    }

    private fun recorded(sent: suspend (LlmProvider) -> Map<String, String>) = runBlocking {
        Golden.check(LlmProvider.entries.map { sent(it) }.reduce { all, one -> all + one })
    }
}
