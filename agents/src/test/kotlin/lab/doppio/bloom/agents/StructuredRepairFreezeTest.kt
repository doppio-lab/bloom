package lab.doppio.bloom.agents

import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** How a structured answer is read and repaired, seen from the synthesis of a research. Frozen before the LLM library changes. */
class StructuredRepairFreezeTest {
    private val runs = FakeAgentRunRepository()
    private val prose = "Désolé, je ne peux pas."

    /** No site: the synthesis is the only call. */
    private fun synthesis(script: ScriptedModel) = ResearchRun(script, known = listOf(knownFact), domain = null, runs = runs)

    @Test
    fun `une réponse illisible est réparée deux fois au plus, puis c'est un seul échec qui compte tous les tokens`() = runTest {
        val script = ScriptedModel(Reply(prose, inputTokens = 100, outputTokens = 7), Reply(prose, inputTokens = 20, outputTokens = 3), Reply(prose, inputTokens = 30, outputTokens = 4))
        val run = synthesis(script)

        assertFailsWith<Exception> { run.start() }

        assertEquals(3, script.calls.size)
        val row = runs.runs.single()
        assertEquals(false, row.success)
        assertEquals(150 to 14, row.inTok to row.outTok)
        assertTrue(run.dossiers.isEmpty() && run.scores.isEmpty())
    }

    @Test
    fun `la réparation va au modèle rapide et l'exécution reste au nom du modèle principal`() = runTest {
        val script = ScriptedModel(Reply(prose), Reply(prose), Reply(DOSSIER))
        val run = synthesis(script)

        run.start()

        assertEquals(listOf(MAIN_MODEL, FAST_MODEL, FAST_MODEL), script.calls.map { it.model })
        assertEquals("Acme recrute.", run.dossiers.single().summary)
        val row = runs.runs.single()
        assertEquals(Triple(MAIN_MODEL, true, 30 to 15), Triple(row.model, row.success, row.inTok to row.outTok))
    }

    @Test
    fun `un champ obligatoire absent est réparé, jamais laissé vide`() = runTest {
        val script = ScriptedModel(Reply("""{"summary":"Acme recrute.","hypotheses":[],"offer":"FORFAIT","disqualifiers":[]}"""), Reply(DOSSIER))
        val run = synthesis(script)

        run.start()

        assertEquals(2, script.calls.size)
        assertTrue("angle" in script.calls[1].userTexts.first(), "the missing field is named to the repairing model")
        assertEquals("Renfort mobile", run.dossiers.single().angle)
    }

    @Test
    fun `un JSON entre balises ou avec un champ inconnu se lit sans autre appel`() = runTest {
        for (answer in listOf("```json\n$DOSSIER\n```", "```\n$DOSSIER\n```", DOSSIER.dropLast(1) + ""","note":"en plus"}""")) {
            val script = ScriptedModel(Reply(answer))
            val run = synthesis(script)
            run.start()
            assertEquals(1, script.calls.size, answer)
            assertEquals("Renfort mobile", run.dossiers.single().angle, answer)
        }
    }

    @Test
    fun `une réponse vide échoue tout de suite, sans réparation`() = runTest {
        val script = ScriptedModel(Reply())
        assertFailsWith<Exception> { synthesis(script).start() }
        assertEquals(1, script.calls.size)
        assertEquals(false, runs.runs.single().success)
    }

    @Test
    fun `la réparation demande le schéma au serveur quand le modèle sait le suivre`() = runTest {
        for (schema in listOf(true, false)) {
            val script = ScriptedModel(Reply(prose), Reply(DOSSIER))
            scriptedLlm(script, schema).askFor<ResearchAgent.DossierOutput>("Consigne", "Question")
            assertEquals(listOf(schema, schema), script.calls.map { it.schemaSent })
        }
    }

    // --- Golden texts ---------------------------------------------------------------------------------

    @Test
    fun `le format décrit dans le prompt est celui enregistré`() = runTest {
        val formats = structuredOutputs.entries.associate { (name, ask) ->
            val sent = onlyRequest(schema = false, ask)
            assertEquals(listOf("Question"), sent.dropLast(1), name)
            "format-$name.txt" to sent.last()
        }
        Golden.check(formats)
    }

    @Test
    fun `avec un schéma, rien n'est ajouté au prompt`() = runTest {
        for ((name, ask) in structuredOutputs) {
            assertEquals(listOf("Question"), onlyRequest(schema = true, ask), name)
        }
    }

    /** The user texts of the first request; the call then fails, its answer does not matter. */
    private suspend fun onlyRequest(schema: Boolean, ask: suspend (Llm) -> Any): List<String> {
        val script = ScriptedModel(Failure(IOException("only the request matters")))
        assertFailsWith<IOException> { ask(scriptedLlm(script, schema)) }
        return script.calls.single().userTexts
    }

    @Test
    fun `le prompt de réparation est celui enregistré`() = runTest {
        val script = ScriptedModel(Reply(prose), Reply(DOSSIER))
        scriptedLlm(script).askFor<ResearchAgent.DossierOutput>("Consigne", "Question")
        val repair = script.calls[1]
        // The error is worded by the JSON parser and changes with its version: only its place is pinned
        val user = repair.userTexts.single().replace(Regex("(?s)(## EXCEPTION\\s*```[^\n]*\n).+?(\n```)")) { it.groupValues[1] + "(parser error)" + it.groupValues[2] }
        Golden.check(mapOf("repair.txt" to "--- system\n${repair.system}\n--- user\n$user\n"))
    }
}

/** The five structured outputs of the agents, by the name their schema carries. */
val structuredOutputs: Map<String, suspend (Llm) -> Any> = mapOf(
    "OutreachDraft" to { it.askFor<WriterAgent.DraftOutput>("Consigne", "Question") },
    "AccountDossier" to { it.askFor<ResearchAgent.DossierOutput>("Consigne", "Question") },
    "ReplyClassification" to { it.askFor<ReplyClassifierAgent.Classification>("Consigne", "Question") },
    "DemandReply" to { it.askFor<DemandReplyAgent.ReplyOutput>("Consigne", "Question") },
    "DemandResearchPlan" to { it.askFor<DemandResearchAgent.PlanOutput>("Consigne", "Question") },
)
