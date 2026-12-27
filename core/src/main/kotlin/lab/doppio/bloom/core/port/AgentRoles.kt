package lab.doppio.bloom.core.port

import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandReplyDraft
import lab.doppio.bloom.core.model.Enrollment
import lab.doppio.bloom.core.model.ReplyClassification
import lab.doppio.bloom.core.model.Sequence
import lab.doppio.bloom.core.model.SequenceStep
import lab.doppio.bloom.core.scoring.ScoreBreakdown

/**
 * Roles the LLM agents play for the rest of the application. The use cases and the routes depend on these,
 * never on the Koog classes that implement them, so the orchestration can be tested with fakes.
 */

/** Writes the message of a sequence step and files it for human review. Returns the draft id. */
interface Drafter {
    suspend fun draft(enrollment: Enrollment, sequence: Sequence, step: SequenceStep): Long
}

/** Collects facts about an account, writes its dossier and recomputes its score. */
interface Researcher {
    suspend fun research(accountId: Long): ScoreBreakdown
}

/** Reads an inbound reply. Decisions that matter (stopping a sequence, opposition) stay in code. */
interface ReplyClassifier {
    suspend fun classify(subject: String?, body: String, accountId: Long?): ReplyClassification
}

/** Writes the Monday memo from the prospecting metrics. */
interface Coach {
    suspend fun weeklyMemo(): String
}

/**
 * Writes the reply to a marketplace demand from [requestText], what the client wrote. Stores nothing: the use
 * case keeps the result, and the owner pastes it on the platform.
 */
interface DemandReplyWriter {
    suspend fun write(demand: Demand, requestText: String, findings: List<DemandFinding> = emptyList()): DemandReplyDraft
}

/** The searches worth running before a reply is written. Generic words only: never a name or a contact detail. */
data class DemandResearchPlan(val appStoreQueries: List<String> = emptyList(), val webQueries: List<String> = emptyList())

/** Reads a request and says what to look up: apps that answer the same need, products or constraints it names. */
interface DemandResearchPlanner {
    suspend fun plan(demand: Demand, requestText: String): DemandResearchPlan
}

/** The token budget of the day is spent: not a failure of the agent, the same call works tomorrow. Never thrown by [ReplyClassifier]. */
open class AgentBudgetExceeded(message: String) : IllegalStateException(message)
