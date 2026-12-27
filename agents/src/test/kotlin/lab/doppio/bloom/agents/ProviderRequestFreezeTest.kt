package lab.doppio.bloom.agents

import kotlinx.coroutines.runBlocking
import kotlin.test.Test

/**
 * What each provider really receives, recorded over HTTP on this machine before the LLM library changes. The order of
 * the fields is part of the record: a model writes them in the order of the schema.
 */
class ProviderRequestFreezeTest {
    @Test
    fun `les schémas envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { name, sent ->
        sent.schemas().entries.associate { (output, schema) -> "schema-$name-$output.json" to schema.goldenText() }
    }

    @Test
    fun `les 7 outils envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { name, sent -> mapOf("tools-$name.json" to sent.tools().goldenText()) }

    @Test
    fun `l'adresse, la clé et les réglages envoyés à chaque fournisseur sont ceux enregistrés`() = recorded { name, sent -> mapOf("request-$name.txt" to sent.settings()) }

    @Test
    fun `la conversation renvoyée après deux outils, dont un en panne, est celle enregistrée`() = recorded { name, sent ->
        mapOf("conversation-$name.json" to sent.conversation().goldenText())
    }

    private fun recorded(record: suspend (name: String, SentRequests) -> Map<String, String>) = runBlocking {
        Golden.check(LlmProvider.entries.map { provider -> record(provider.name.lowercase(), SentRequests(provider) { httpLlm(provider, it) }) }.reduce { all, one -> all + one })
    }
}
