package lab.doppio.bloom.agents

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.WebPage
import lab.doppio.bloom.core.port.WebPages
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * What the two agents with tools rely on, frozen before the LLM library changes. The tests describe today's
 * behaviour, defects included: "CHANGES ON PURPOSE" marks what a later step of the migration will edit here.
 */
class ToolLoopFreezeTest {
    private val done = Reply("Exploration terminée.")
    private val runs = FakeAgentRunRepository()

    /** Plays [explore] while tools are offered, then answers the synthesis with a valid dossier. */
    private fun exploring(explore: suspend (call: ReceivedCall, number: Int) -> ScriptedAnswer) =
        ScriptedModel { call, number -> if (call.offeredTools.isEmpty()) Reply(DOSSIER) else explore(call, number) }

    private fun ScriptedModel.explorations() = calls.filter { it.offeredTools.isNotEmpty() }

    @Test
    fun `une recherche lit une page, garde une citation, puis écrit le dossier et le score`() = runTest {
        var quoteId = ""
        val script = ScriptedModel { call, number ->
            when (number) {
                1 -> Reply(tools = listOf(readPage(HOME)))
                2 -> Reply(tools = listOf(recordQuote(HOME, "Nous réécrivons notre application en 2027", "MOBILE_PROJECT")))
                3 -> done.also { quoteId = Regex("identifiant (\\S+)").find(call.lastResults.single().text)!!.groupValues[1] }
                else -> Reply("""{"summary":"Refonte prévue.","hypotheses":[{"statement":"Une refonte arrive","factIds":["$quoteId"]}],"angle":"Refonte","offer":"FORFAIT","disqualifiers":[]}""")
            }
        }
        val run = ResearchRun(script, runs = runs)

        val score = run.start()

        assertEquals(listOf("readPage", "recordQuote"), script.calls[0].offeredTools.sorted())
        assertEquals(listOf(MAIN_MODEL, MAIN_MODEL, MAIN_MODEL, MAIN_MODEL), script.calls.map { it.model })
        assertTrue(HOME_TEXT in script.calls[1].lastResults.single().text, "the page reaches the model")
        val fact = run.facts.single()
        assertEquals("Nous réécrivons notre application en 2027", fact.statement)
        assertEquals(quoteId, fact.id)
        assertEquals(listOf(fact.id), run.signals.single().factIds)
        assertEquals("Refonte prévue.", run.dossiers.single().summary)
        assertEquals(1, run.dossiers.single().hypotheses.size, "the hypothesis cites the recorded quote")
        assertEquals(listOf(score), run.scores)
        assertEquals(EventType.ACCOUNT_RESEARCHED, run.events.events.single().type)
        assertEquals(listOf("research-explore" to true, "research-synthesis" to true), runs.runs.map { it.agent to it.success })
    }

    /** 9 calls, 10 with Koog, which paid for the 10th and never used its answer. */
    @Test
    fun `une exploration sans fin s'arrête à 9 appels, garde ses citations et la synthèse a lieu`() = runTest {
        val script = exploring { _, number ->
            when (number) {
                9 -> Reply(tools = listOf(recordQuote(HOME, "Notre équipe mobile recrute")))
                10 -> Reply(tools = listOf(recordQuote(HOME, "Nous réécrivons notre application")))
                else -> Reply(tools = listOf(readPage(HOME)))
            }
        }
        val run = ResearchRun(script, runs = runs)

        run.start()

        assertEquals(9, script.explorations().size)
        assertEquals(listOf("Notre équipe mobile recrute"), run.facts.map { it.statement }, "the tools of the 9th answer run, there is no 10th")
        assertEquals("Acme recrute.", run.dossiers.single().summary)
        assertEquals(1, run.scores.size)
        val (explore, synthesis) = runs.runs
        assertEquals(false, explore.success)
        assertEquals(90 to 45, explore.inTok to explore.outTok, "every call of the loop is counted")
        assertEquals(true, synthesis.success)
    }

    @Test
    fun `une exploration qui conclut au 9e appel réussit`() = runTest {
        val script = exploring { _, number -> if (number == 9) done else Reply(tools = listOf(readPage(HOME))) }
        ResearchRun(script, runs = runs).start()
        assertEquals(9, script.explorations().size)
        assertEquals(true, runs.runs.first().success)
    }

    @Test
    fun `une exploration qui conclut au 10e appel a déjà dépassé la limite`() = runTest {
        val script = exploring { _, number -> if (number == 10) done else Reply(tools = listOf(readPage(HOME))) }
        ResearchRun(script, runs = runs).start()
        assertEquals(false, runs.runs.first().success)
    }

    @Test
    fun `le coach s'arrête à 7 appels et échoue`() = runTest {
        val script = ScriptedModel(ask("pipeline", "{}"))
        val coach = CoachRun(script, runs)

        assertFailsWith<Exception> { coach.start() }

        assertEquals(7, script.calls.size)
        val run = runs.runs.single()
        assertEquals("weekly-coach" to false, run.agent to run.success)
        assertEquals(70 to 35, run.inTok to run.outTok)
    }

    @Test
    fun `le coach qui conclut au 7e appel rend sa note`() = runTest {
        val script = ScriptedModel { _, number -> if (number == 7) Reply("La note") else ask("pipeline", "{}") }
        assertEquals("La note", CoachRun(script, runs).start())
        assertEquals(true, runs.runs.single().success)
    }

    @Test
    fun `un outil en panne renvoie un texte au modèle et la boucle continue`() = runTest {
        val broken = object : WebPages {
            override suspend fun read(accountId: AccountId, url: String, maxChars: Int): WebPage? = throw IOException("site en panne")
            override suspend fun sitemap(domain: String): List<String> = emptyList()
        }
        val script = exploring { _, number -> if (number == 1) Reply(tools = listOf(readPage(HOME))) else done }

        ResearchRun(script, web = broken, runs = runs).start()

        val result = script.explorations()[1].lastResults.single()
        assertEquals("readPage", result.tool)
        assertTrue("readPage" in result.text && "site en panne" in result.text, result.text)
        assertEquals(true, runs.runs.first().success)
    }

    /** The exact sentence is the library's own and quotes a Kotlin signature: only the name of the tool is relied on. */
    @Test
    fun `un argument manquant ou un JSON illisible renvoie un texte au modèle et la boucle continue`() = runTest {
        for (arguments in listOf("{}", "{url")) {
            val script = exploring { _, number -> if (number == 1) ask("readPage", arguments) else done }
            val log = FakeAgentRunRepository()

            ResearchRun(script, runs = log).start()

            val result = script.explorations()[1].lastResults.single()
            assertEquals("readPage", result.tool, arguments)
            assertTrue(result.text.isNotBlank(), arguments)
            assertEquals(true, log.runs.first().success, arguments)
        }
    }

    @Test
    fun `un outil inconnu renvoie un texte au modèle et la boucle continue`() = runTest {
        val script = exploring { _, number -> if (number == 1) ask("readMind", "{}") else done }

        ResearchRun(script, runs = runs).start()

        val sent = script.explorations()[1].turns.drop(2).joinToString("\n") { it.text + it.results }
        assertTrue("readMind" in sent, sent)
        assertEquals(true, runs.runs.first().success)
    }

    @Test
    fun `un nombre envoyé entre guillemets est accepté`() = runTest {
        for (days in listOf("7", "\"7\"")) {
            val script = ScriptedModel(ask("countEvents", """{"type":"EMAIL_SENT","days":$days}"""), Reply("La note"))
            val coach = CoachRun(script)

            assertEquals("La note", coach.start())

            assertEquals(listOf(Instant.parse("2026-10-30T10:00:00Z")), coach.countedSince, days)
            assertEquals(ToolResult("countEvents", "\"7\""), script.calls[1].lastResults.single(), "a result is sent as a JSON string")
        }
    }

    @Test
    fun `deux outils demandés ensemble tournent l'un après l'autre, dans l'ordre`() = runTest {
        val steps = mutableListOf<String>()
        val pages = FakeWebPages(mapOf("https://acme.fr/a" to "Page A", "https://acme.fr/b" to "Page B"))
        val slow = object : WebPages by pages {
            override suspend fun read(accountId: AccountId, url: String, maxChars: Int): WebPage? {
                steps += "début $url"
                // The first page is the slower one: run together, B would end before A
                delay(if (url.endsWith("a")) 60 else 1)
                return pages.read(accountId, url, maxChars).also { steps += "fin $url" }
            }
        }
        val script = exploring { _, number -> if (number == 1) Reply(tools = listOf(readPage("https://acme.fr/a"), readPage("https://acme.fr/b"))) else done }

        ResearchRun(script, web = slow, runs = runs).start()

        assertEquals(listOf("début https://acme.fr/a", "fin https://acme.fr/a", "début https://acme.fr/b", "fin https://acme.fr/b"), steps)
        val results = script.explorations()[1].lastResults
        assertEquals(listOf(true, true), listOf("Page A" in results[0].text, "Page B" in results[1].text), "both results go back in one turn")
    }

    @Test
    fun `les tokens de tous les appels d'une boucle sont additionnés`() = runTest {
        val script = ScriptedModel(ask("pipeline", "{}").copy(inputTokens = 100, outputTokens = 7), Reply("La note", inputTokens = 230, outputTokens = 40))
        CoachRun(script, runs).start()
        val run = runs.runs.single()
        assertEquals(330 to 47, run.inTok to run.outTok)
        assertEquals(MAIN_MODEL, run.model)
    }

    @Test
    fun `une boucle coupée en route garde les tokens déjà payés`() = runTest {
        val script = ScriptedModel(ask("pipeline", "{}").copy(inputTokens = 100, outputTokens = 7), Failure(IOException("coupure")))

        assertFailsWith<IOException> { CoachRun(script, runs).start() }

        assertEquals(2, script.calls.size, "a failed call is not sent again")
        val run = runs.runs.single()
        assertEquals(false, run.success)
        assertEquals(100 to 7, run.inTok to run.outTok)
    }

    @Test
    fun `une exploration coupée en route laisse la synthèse se faire`() = runTest {
        val script = exploring { _, number -> if (number == 1) Reply(tools = listOf(readPage(HOME), recordQuote(HOME, "Notre équipe mobile recrute"))) else Failure(IOException("coupure")) }
        val run = ResearchRun(script, runs = runs)

        run.start()

        assertEquals(listOf("Notre équipe mobile recrute"), run.facts.map { it.statement })
        assertEquals(1, run.dossiers.size)
        assertEquals(listOf(false, true), runs.runs.map { it.success })
    }

    @Test
    fun `une réponse vide est une erreur`() = runTest {
        assertFailsWith<Exception> { CoachRun(ScriptedModel(Reply()), runs).start() }
        assertEquals(false, runs.runs.single().success)
        assertEquals(10 to 5, runs.runs.single().let { it.inTok to it.outTok })
    }

    @Test
    fun `un texte avec un appel d'outil, à la première réponse, fait tourner l'outil`() = runTest {
        val web = FakeWebPages(mapOf(HOME to HOME_TEXT))
        val script = exploring { _, number -> if (number == 1) Reply("Je commence.", listOf(readPage(HOME))) else done }
        ResearchRun(script, web = web, runs = runs).start()
        assertEquals(listOf(HOME), web.reads)
        assertEquals(2, script.explorations().size)
    }

    /** With Koog the text ended the exploration and the tool call was lost. */
    @Test
    fun `un texte avec un appel d'outil, après un outil, fait tourner l'outil et l'exploration continue`() = runTest {
        val web = FakeWebPages(mapOf(HOME to HOME_TEXT, "https://acme.fr/jobs" to "Offres"))
        val script = exploring { _, number ->
            when (number) {
                1 -> Reply(tools = listOf(readPage(HOME)))
                2 -> Reply("Je lis la page carrières.", listOf(readPage("https://acme.fr/jobs")))
                else -> done
            }
        }
        ResearchRun(script, web = web, runs = runs).start()
        assertEquals(listOf(HOME, "https://acme.fr/jobs"), web.reads)
        assertEquals(3, script.explorations().size)
        assertTrue("Offres" in script.explorations()[2].lastResults.single().text)
        assertTrue(script.explorations()[2].turns.any { it.role == "assistant" && it.text == "Je lis la page carrières." }, "the text stays in the conversation")
        assertEquals(true, runs.runs.first().success)
    }

    @Test
    fun `le coach qui écrit un texte avec un appel d'outil continue, et sa note est le dernier texte`() = runTest {
        val script = ScriptedModel(ask("pipeline", "{}"), Reply("Je compte aussi les envois.", listOf(AskedTool("countEvents", """{"type":"EMAIL_SENT","days":7}"""))), Reply("La note"))

        assertEquals("La note", CoachRun(script, runs).start())

        assertEquals(3, script.calls.size)
        assertEquals(ToolResult("countEvents", "\"7\""), script.calls[2].lastResults.single())
    }
}
