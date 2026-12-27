package lab.doppio.bloom.agents.live

import kotlinx.coroutines.withContext
import lab.doppio.bloom.agents.AgentName
import lab.doppio.bloom.agents.DemandReplyAgent
import lab.doppio.bloom.agents.DemandResearchAgent
import lab.doppio.bloom.agents.FakeAccountRepository
import lab.doppio.bloom.agents.FakeAgentRunRepository
import lab.doppio.bloom.agents.FakeContactRepository
import lab.doppio.bloom.agents.FakeDraftRepository
import lab.doppio.bloom.agents.FakeEventRepository
import lab.doppio.bloom.agents.FakeFactRepository
import lab.doppio.bloom.agents.Llm
import lab.doppio.bloom.agents.LlmConfig
import lab.doppio.bloom.agents.LlmEngine
import lab.doppio.bloom.agents.LlmProvider
import lab.doppio.bloom.agents.ReplyClassifierAgent
import lab.doppio.bloom.agents.ResearchLimits
import lab.doppio.bloom.agents.ResearchRun
import lab.doppio.bloom.agents.RunTracker
import lab.doppio.bloom.agents.ScriptedModel
import lab.doppio.bloom.agents.StopReason
import lab.doppio.bloom.agents.TokenCounter
import lab.doppio.bloom.agents.WriterAgent
import lab.doppio.bloom.agents.fixedClock
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.Enrollment
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.model.Persona
import lab.doppio.bloom.core.model.Sector
import lab.doppio.bloom.core.model.Sequence
import lab.doppio.bloom.core.model.SequenceStep
import java.io.File
import java.util.Locale

/**
 * The real agents on Anthropic, through Spring AI, with invented inputs. The cheapest calls come first and the first
 * failure ends it. No answer is repaired: a phase has no call left for that.
 *
 * @param url null for the real address.
 */
class PaidAnthropicRun(url: String?, key: String, private val report: File) {
    private val runs = FakeAgentRunRepository()
    private val tracker = RunTracker(runs, clock = fixedClock)
    private val anthropic = Llm.from(LlmConfig(LlmProvider.ANTHROPIC, apiKey = key, baseUrl = url, engine = LlmEngine.SPRING))

    // Both count tokens: the inner one is given a counter that nobody reads
    private val cap = CallCap({ request -> withContext(TokenCounter()) { anthropic.call(request) } }, MAX_CALLS)
    private val llm = Llm(anthropic.label, cap, anthropic.research, anthropic.fast, strictSchema = true)
    private val results = mutableListOf<String>()

    suspend fun run() {
        var outcome = "FAILED"
        try {
            phase("Reply classification", 1) {
                val (expected, body) = InventedInputs.replies.first()
                "expected $expected, got ${ReplyClassifierAgent(llm, tracker, fixedClock).classify("Re: votre application", body, 1).intent}"
            }
            phase("Demand research plan", 1) {
                val plan = DemandResearchAgent(llm, tracker).plan(InventedInputs.demand, InventedInputs.REQUEST)
                "App Store ${plan.appStoreQueries}, web ${plan.webQueries}"
            }
            phase("Demand reply", 1) {
                val draft = DemandReplyAgent(llm, tracker, SENDER, maxRepairs = 0).write(InventedInputs.demand, InventedInputs.REQUEST)
                "guard ${draft.guardReport}, body: ${draft.body}"
            }
            phase("Email draft", 1) {
                val drafts = FakeDraftRepository()
                writer(drafts).draft(enrollment, sequence, sequence.steps.single())
                drafts.created.single().let { "guard ${it.guardReport}, body: ${it.body}" }
            }
            phase("Research: exploration, then dossier", ResearchLimits.MAX_MODEL_CALLS + 1) {
                val research = ResearchRun(ScriptedModel(), domain = InventedInputs.DOMAIN, web = InventedInputs.site(), runs = runs, llm = llm)
                research.start()
                // The research goes on without its exploration when that one fails: here it is a failure
                val exploration = runs.runs.single { it.agent == AgentName.RESEARCH_EXPLORE }
                check(exploration.success) { "The exploration failed: ${exploration.error}" }
                check(research.facts.isNotEmpty()) { "The exploration kept no verified quote" }
                "quotes ${research.facts.map { it.statement }}, angle: ${research.dossiers.single().angle}"
            }
            val replies = cap.made.mapNotNull { it.reply }
            val logged = runs.runs.sumOf { it.inTok } to runs.runs.sumOf { it.outTok }
            check(logged == replies.sumOf { it.inputTokens } to replies.sumOf { it.outputTokens }) { "agent_runs holds $logged tokens, not what the replies said" }
            outcome = "PASSED"
        } catch (e: Exception) {
            results += "- STOPPED: ${e.message}"
            throw e
        } finally {
            write(outcome)
        }
    }

    private suspend fun phase(name: String, calls: Int, block: suspend () -> String) {
        results += "- $name: ${cap.phase(calls, block).replace("\n", " ")}"
        println(results.last())
        check(cap.made.none { it.reply?.stop == StopReason.TRUNCATED }) { "$name: an answer was cut at the token limit" }
    }

    private val sequence = Sequence(id = 1, name = "Découverte", offer = Offer.DISCOVERY, steps = listOf(SequenceStep(index = 0, channel = Channel.EMAIL, delayBusinessDays = 0, intent = "Premier contact")))
    private val enrollment = Enrollment(id = 7, contactId = 3, sequenceId = 1, status = EnrollmentStatus.ACTIVE, nextStep = 0, lastActionAt = null, enrolledAt = "2026-11-01T08:00:00Z")

    private fun writer(drafts: FakeDraftRepository) = WriterAgent(
        llm = llm,
        accountRepo = FakeAccountRepository(listOf(Account(id = 1, name = "Acme", sector = Sector.OTHER))),
        contactRepo = FakeContactRepository(listOf(Contact(id = 3, accountId = 1, fullName = "Claire Martin", role = "CTO", persona = Persona.CTO, email = "claire@acme.test", dataSource = "annuaire"))),
        draftRepo = drafts, eventRepo = FakeEventRepository(), factRepo = FakeFactRepository(InventedInputs.facts), tracker = tracker, senderName = SENDER, maxRepairs = 0,
    )

    private fun write(outcome: String) {
        fun cost(call: CallCap.Made): Double {
            val (input, output) = if (call.model == anthropic.fast) HAIKU_PRICES else SONNET_PRICES
            return call.reply?.let { (it.inputTokens * input + it.outputTokens * output) / 1_000_000 } ?: 0.0
        }
        fun dollars(amount: Double) = "$" + String.format(Locale.ROOT, "%.4f", amount)
        val calls = cap.made.mapIndexed { i, it -> "| ${i + 1} | ${it.model.value} | ${it.reply?.inputTokens ?: "?"} | ${it.reply?.outputTokens ?: "?"} | ${it.reply?.stop ?: "failed"} | ${dollars(cost(it))} |" }
        report.absoluteFile.parentFile.mkdirs()
        report.writeText(
            (listOf("# Anthropic through Spring AI: $outcome", "", "${cap.made.size} calls, $MAX_CALLS at most. Cost at the prices of 2026-12-26, before taxes: ${dollars(cap.made.sumOf(::cost))}.", "") +
                listOf("| Call | Model | Input tokens | Output tokens | Stop | Cost |", "| --- | --- | --- | --- | --- | --- |") + calls + listOf("", "## Results", "") + results)
                .joinToString("\n", postfix = "\n"),
        )
    }

    private companion object {
        const val MAX_CALLS = 14
        const val SENDER = "Renaud"

        /** Dollars per million tokens, input then output. */
        val SONNET_PRICES = 2.0 to 10.0
        val HAIKU_PRICES = 1.0 to 5.0
    }
}
