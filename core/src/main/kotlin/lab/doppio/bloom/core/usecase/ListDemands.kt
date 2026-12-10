package lab.doppio.bloom.core.usecase

import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.model.DemandReplyState
import lab.doppio.bloom.core.port.DemandReplyRepository
import lab.doppio.bloom.core.port.DemandRow
import lab.doppio.bloom.core.references.ReferenceLibrary

/** A demand as the dashboard shows it: the request, the reply prepared for it and where its preparation stands. */
@Serializable
data class DemandView(
    val demand: Demand,
    val state: DemandReplyState,
    /** A reply is being written right now. */
    val running: Boolean,
    /** Page reading is on: a reply can be prepared without pasted text. */
    val canReadPage: Boolean,
    val reply: DemandReply? = null,
    /** Name of the client the reply cites, when it cites one. */
    val referenceClient: String? = null,
    /** Why the last try left no new reply. */
    val error: String? = null,
    val closedAs: DemandClosure? = null,
)

/** The demands that were not dismissed, newest first, each with its reply and its state. */
class ListDemands(private val demands: DemandReplyRepository, private val prepare: PrepareDemandReply) {
    suspend operator fun invoke(limit: Int = 30): List<DemandView> = demands.demandRows(limit).map { row ->
        DemandView(
            demand = row.demand,
            state = stateOf(row, prepare.readsPages),
            running = prepare.isRunning(row.demand.key),
            canReadPage = prepare.readsPages,
            reply = row.reply,
            referenceClient = row.reply?.referenceKey?.let { ReferenceLibrary.byKey(it)?.client },
            error = row.attempt.error.takeIf { row.attempt.outcome != DemandReplyOutcome.NO_TEXT },
            closedAs = row.closure,
        )
    }

    companion object {
        /** Where the preparation of a reply stands, from what is stored. */
        fun stateOf(row: DemandRow, canReadPage: Boolean): DemandReplyState = when {
            row.closure != null -> DemandReplyState.CLOSED
            row.reply != null -> DemandReplyState.READY
            row.attempt.outcome == DemandReplyOutcome.NO_TEXT -> DemandReplyState.NEEDS_TEXT
            row.attempt.outcome != null -> DemandReplyState.FAILED
            canReadPage && row.pageReadAt == null -> DemandReplyState.PREPARING
            else -> DemandReplyState.NEEDS_TEXT
        }
    }
}
