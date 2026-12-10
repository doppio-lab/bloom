package lab.doppio.bloom.agents

import ai.koog.agents.core.tools.annotations.LLMDescription
import ai.koog.prompt.dsl.prompt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.guard.DemandReplyGuard
import lab.doppio.bloom.core.guard.DemandReplyGuardInput
import lab.doppio.bloom.core.guard.MessageGuard
import lab.doppio.bloom.core.guard.Violation
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandFindingKind
import lab.doppio.bloom.core.model.DemandReplyDraft
import lab.doppio.bloom.core.port.DemandReplyWriter
import lab.doppio.bloom.core.references.ReferenceLibrary

/**
 * Writes the reply to a marketplace demand. Same loop as the writer agent: write, check with the guard, repair
 * (twice at most). The reply is always handed back with its guard report: the owner reads both before pasting.
 * Nothing is stored here and nothing is posted: the use case keeps the reply, a person pastes it on the platform.
 */
class DemandReplyAgent(
    private val llm: Llm,
    private val tracker: RunTracker,
    private val senderName: String,
    private val maxRepairs: Int = DemandReplyAgentLimits.MAX_REPAIRS,
) : DemandReplyWriter {
    @Serializable
    @SerialName("DemandReply")
    @LLMDescription(OutputTexts.DEMAND_REPLY)
    data class ReplyOutput(
        @property:LLMDescription(OutputTexts.DEMAND_UNDERSTANDING) val understanding: String,
        @property:LLMDescription(OutputTexts.DEMAND_ANGLE) val angle: String,
        @property:LLMDescription(OutputTexts.DEMAND_BODY) val body: String,
        @property:LLMDescription(OutputTexts.DEMAND_CAUTION) val caution: String,
        @property:LLMDescription(OutputTexts.DEMAND_REFERENCE) val referenceKey: String,
    )

    override suspend fun write(demand: Demand, requestText: String, findings: List<DemandFinding>): DemandReplyDraft {
        val context = Prompts.demandReplyContext(demand, requestText, ReferenceLibrary.publicCaseStudies, findings)
        // The summaries of what the research found (a rating, a number of reviews): those numbers may be repeated.
        // The content of a finding is free text and sources nothing
        val researched = findings.joinToString("\n") { it.summary }
        val appsFound = findings.filter { it.kind == DemandFindingKind.APP }.map { it.summary }
        // Everything the client wrote: a number or a name found there may be repeated in the reply
        val written = listOfNotNull(demand.title, demand.budget, requestText).joinToString("\n")

        var attempt = 0
        var output: ReplyOutput
        var violations: List<Violation>
        var feedback = ""
        do {
            output = tracker.track(AgentName.DEMAND_REPLY, null, llm.writer) {
                val r = llm.structured<ReplyOutput>(
                    prompt = prompt("demand-reply-${demand.key}-$attempt") {
                        system(Prompts.demandReply(senderName))
                        user(context + feedback)
                    },
                    model = llm.writer,
                )
                r.data to r
            }
            violations = DemandReplyGuard.check(DemandReplyGuardInput(output.body, written, output.referenceKey.trim().ifEmpty { null }, researched, appsFound))
            feedback = Prompts.writerRepair(output.body, violations)
            attempt++
        } while (!MessageGuard.isPublishable(violations) && attempt <= maxRepairs)

        return DemandReplyDraft(
            understanding = output.understanding.trim(),
            angle = output.angle.trim(),
            body = output.body.trim(),
            caution = output.caution.trim().ifEmpty { null },
            referenceKey = output.referenceKey.trim().ifEmpty { null },
            guardReport = violations.map { it.toString() },
        )
    }
}
