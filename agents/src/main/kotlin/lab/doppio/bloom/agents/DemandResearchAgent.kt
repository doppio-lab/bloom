package lab.doppio.bloom.agents

import ai.koog.agents.core.tools.annotations.LLMDescription
import ai.koog.prompt.dsl.prompt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.port.DemandResearchPlan
import lab.doppio.bloom.core.port.DemandResearchPlanner

/**
 * Chooses what to look up before a reply to a marketplace demand is written: a few words for the App Store, a
 * few for the web. One call on the fast model. It only proposes words: the use case cleans them, bounds them and
 * runs the searches, so nothing the request says can make Bloom fetch an address.
 */
class DemandResearchAgent(private val llm: Llm, private val tracker: RunTracker) : DemandResearchPlanner {
    @Serializable
    @SerialName("DemandResearchPlan")
    @LLMDescription(OutputTexts.RESEARCH_PLAN)
    data class PlanOutput(
        @property:LLMDescription(OutputTexts.RESEARCH_APP_QUERIES) val appStoreQueries: List<String> = emptyList(),
        @property:LLMDescription(OutputTexts.RESEARCH_WEB_QUERIES) val webQueries: List<String> = emptyList(),
    )

    override suspend fun plan(demand: Demand, requestText: String): DemandResearchPlan =
        tracker.track(AgentName.DEMAND_RESEARCH, null, llm.fast) {
            val r = llm.structured<PlanOutput>(
                prompt = prompt("demand-research-${demand.key}") {
                    system(Prompts.demandResearch)
                    user(Prompts.demandResearchInput(demand, requestText))
                },
                model = llm.fast,
            )
            DemandResearchPlan(r.data.appStoreQueries, r.data.webQueries) to r
        }
}
