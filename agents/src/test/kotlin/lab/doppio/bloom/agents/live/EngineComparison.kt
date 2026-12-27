package lab.doppio.bloom.agents.live

import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.agents.AgentName
import lab.doppio.bloom.agents.FakeAgentRunRepository
import lab.doppio.bloom.agents.Llm
import lab.doppio.bloom.agents.LlmConfig
import lab.doppio.bloom.agents.LlmEngine
import lab.doppio.bloom.agents.LlmProvider
import lab.doppio.bloom.agents.Prompts
import lab.doppio.bloom.agents.ReplyClassifierAgent
import lab.doppio.bloom.agents.ResearchLimits
import lab.doppio.bloom.agents.ResearchRun
import lab.doppio.bloom.agents.RunTracker
import lab.doppio.bloom.agents.ScriptedModel
import lab.doppio.bloom.agents.SiteResearchTools
import lab.doppio.bloom.agents.ToolLoop
import lab.doppio.bloom.agents.fixedClock
import java.io.File

/** What one engine did with the inputs of the comparison. */
class EngineMeasures {
    /** Tokens read by the model at each call of the recorded conversation. Null: Ollama did not say. */
    var promptTokens: List<Int?> = emptyList()
    var correctIntents = 0
    var quotes = 0

    /** The runs that failed, by a name that is the same for both engines. */
    val failures = mutableSetOf<String>()

    /** Answers stopped by the limit of the relay. */
    var cut = 0
}

/** The thresholds of the design, section 4. They were set before the run and do not move after it. */
object Thresholds {
    private const val EXTRA_TOKENS_PERCENT = 5
    private const val FEWER_INTENTS = 2

    /** Why the switch to Spring must not happen. Empty: nothing against it here. */
    fun passed(koog: EngineMeasures, spring: EngineMeasures): List<String> = buildList {
        val before = counted(koog)
        val after = counted(spring)
        when {
            before == null || after == null -> add("input tokens: not measured, the counts of Ollama are missing or do not grow with the conversation")
            after * 100 > before * (100 + EXTRA_TOKENS_PERCENT) -> add("input tokens: $after with Spring, $before with Koog, more than $EXTRA_TOKENS_PERCENT % over")
        }
        if (spring.promptTokens.size > koog.promptTokens.size) add("model calls: ${spring.promptTokens.size} with Spring, ${koog.promptTokens.size} with Koog")
        if (spring.correctIntents <= koog.correctIntents - FEWER_INTENTS) add("intents: ${spring.correctIntents} correct with Spring, ${koog.correctIntents} with Koog")
        if (spring.quotes < koog.quotes) add("quotes: ${spring.quotes} with Spring, ${koog.quotes} with Koog")
        (spring.failures - koog.failures).forEach { add("failed with Spring only: $it") }
    }

    /** A server that leaves out what it has in cache would make any comparison wrong. */
    private fun counted(engine: EngineMeasures): Int? = engine.promptTokens.filterNotNull()
        .takeIf { it.isNotEmpty() && it.size == engine.promptTokens.size && it.zipWithNext().all { (one, next) -> next > one } }?.sum()
}

/** The same inputs through Koog and through Spring, on one local model. The report is written as it goes: an interrupted run leaves what it measured. */
class EngineComparison(private val ollama: String, private val model: String, private val report: File) {
    val measures = LlmEngine.entries.associateWith { EngineMeasures() }
    private val koog = measures.getValue(LlmEngine.KOOG)
    private val spring = measures.getValue(LlmEngine.SPRING)
    private val details = mutableListOf<String>()

    /** Returns the thresholds passed. */
    suspend fun run(): List<String> {
        write(finished = false)
        bothEngines(1, "recorded conversation", maxTokens = 1, InventedInputs.recordedExploration) { engine, llm, relay, _ ->
            ToolLoop(llm, llm.research, tools().specs, ResearchLimits.MAX_MODEL_CALLS).run(Prompts.researcher, TASK)
            engine.promptTokens = relay.calls.map { it.promptTokens }
            "input tokens ${engine.promptTokens}"
        }
        bothEngines(InventedInputs.replies.size, "reply") { engine, llm, _, i ->
            val (expected, body) = InventedInputs.replies[i]
            val intent = ReplyClassifierAgent(llm, RunTracker(FakeAgentRunRepository(), clock = fixedClock), fixedClock).classify("Re: votre application", body, 1).intent
            if (intent == expected) engine.correctIntents++
            "expected $expected, got $intent"
        }
        bothEngines(EXPLORATIONS, "exploration") { engine, llm, _, _ ->
            val tools = tools()
            // Quotes recorded before a failure are kept by the agent too
            try {
                RunTracker(FakeAgentRunRepository(), clock = fixedClock).track(AgentName.RESEARCH_EXPLORE, 1, llm.research) {
                    ToolLoop(llm, llm.research, tools.specs, ResearchLimits.MAX_MODEL_CALLS).run(Prompts.researcher, TASK)
                }
            } finally {
                engine.quotes += tools.recorded.size
            }
            "${tools.recorded.size} verified quotes"
        }
        bothEngines(DOSSIERS, "dossier") { _, llm, _, _ ->
            val run = ResearchRun(ScriptedModel(), known = InventedInputs.facts, domain = null, llm = llm)
            run.start()
            "${run.dossiers.single().hypotheses.size} hypotheses kept"
        }
        write(finished = true)
        return Thresholds.passed(koog, spring)
    }

    private fun tools() = SiteResearchTools(1, InventedInputs.DOMAIN, InventedInputs.site(), fixedClock)

    /** Each engine goes first in turn: what the first one leaves in memory must not always help the same one. */
    private suspend fun bothEngines(
        times: Int, name: String, maxTokens: Int = MAX_TOKENS, script: List<String> = emptyList(),
        run: suspend (EngineMeasures, Llm, OllamaRelay, Int) -> String,
    ) {
        repeat(times) { i ->
            for (engine in if (i % 2 == 0) LlmEngine.entries else LlmEngine.entries.reversed()) {
                val measured = measures.getValue(engine)
                val label = "$name ${i + 1}"
                OllamaRelay(ollama, maxTokens, script).use { relay ->
                    val llm = Llm.from(LlmConfig(LlmProvider.OLLAMA, baseUrl = relay.url, model = model, engine = engine))
                    val outcome = try {
                        run(measured, llm, relay, i)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        measured.failures += label
                        "FAILED: ${e.message}"
                    }
                    if (script.isEmpty()) measured.cut += relay.calls.count { it.cut }
                    details += "- $label, ${engine.name.lowercase()}: $outcome (${relay.calls.size} requests)"
                }
                println(details.last())
                write(finished = false)
            }
        }
    }

    private fun write(finished: Boolean) {
        val passed = Thresholds.passed(koog, spring)
        val verdict = when {
            !finished -> "Not finished: the figures below are partial."
            passed.isEmpty() -> "No threshold passed."
            else -> "STOP, stay on Koog:\n" + passed.joinToString("\n") { "- $it" }
        }
        fun row(name: String, stop: String, value: (EngineMeasures) -> Any) = "| $name | ${value(koog)} | ${value(spring)} | $stop |"
        report.absoluteFile.parentFile.mkdirs()
        report.writeText(
            listOf(
                "# Koog and Spring AI on Ollama, model $model", "", verdict, "",
                "| Measure | Koog | Spring | Stop if |", "| --- | --- | --- | --- |",
                row("Input tokens, recorded conversation", "Spring over by more than 5 %") { m -> m.promptTokens.sumOf { it ?: 0 } },
                row("Model calls, recorded conversation", "one more with Spring") { it.promptTokens.size },
                row("Correct intents, out of ${InventedInputs.replies.size}", "2 fewer with Spring") { it.correctIntents },
                row("Verified quotes, $EXPLORATIONS explorations", "fewer with Spring") { it.quotes },
                row("Failed runs", "one that fails with Spring only") { it.failures.size },
                row("Answers cut at $MAX_TOKENS tokens by the relay", "for information") { it.cut },
                "", "## Runs", "",
            ).plus(details).joinToString("\n", postfix = "\n"),
        )
    }

    private companion object {
        /** Twice what production allows an answer of Anthropic: enough for a local model that reasons first. */
        const val MAX_TOKENS = 4_000
        const val EXPLORATIONS = 5
        const val DOSSIERS = 3
        val TASK = Prompts.researchTask("Acme", InventedInputs.DOMAIN)
    }
}
