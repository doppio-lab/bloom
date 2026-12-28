package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.guard.DemandTraps
import lab.doppio.bloom.core.guard.NamedApps
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandFindingKind
import lab.doppio.bloom.core.model.DemandPage
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyBasis
import lab.doppio.bloom.core.model.DemandReplyLimits
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.model.DemandReplyState
import lab.doppio.bloom.core.model.iso
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.DemandPages
import lab.doppio.bloom.core.port.DemandReplyRepository
import lab.doppio.bloom.core.port.DemandReplyWriter
import lab.doppio.bloom.core.port.DemandRow
import org.slf4j.LoggerFactory

/**
 * Prepares the reply to one marketplace demand. The text of the request comes from what the owner pasted or,
 * when page reading is on ([pages] is bound), from the public page of the project. That text goes to the writer
 * and is never stored: only the reply is. Before writing, [research] looks up what would make the reply rest on
 * more than the request. The owner copies the reply and pastes it on the platform.
 */
class PrepareDemandReply(
    private val demands: DemandReplyRepository,
    private val writer: DemandReplyWriter,
    private val clock: Clock,
    private val pages: DemandPages? = null,
    private val research: ResearchDemand? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Demands being prepared right now: a second request for the same one is refused. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    /**
     * Pages read and not yet turned into a reply. Kept in memory only, so a new try after a writer failure costs
     * no second request to the platform; lost on restart, on purpose.
     */
    private val pagesRead = ConcurrentHashMap<String, DemandPage>()

    /** True when the page of a project can be read, so a reply can be prepared without pasted text. */
    val readsPages: Boolean get() = pages != null

    fun isRunning(key: String): Boolean = key in running

    fun remembersPage(key: String): Boolean = pagesRead.containsKey(key)

    sealed interface Request {
        /** The demand is reserved: the caller launches [run], which gives the state the demand ends in. */
        class Accepted(val run: suspend () -> DemandReplyState) : Request
        data object NotFound : Request
        data object Closed : Request
        data object AlreadyRunning : Request
    }

    /**
     * Checks that a reply can be prepared for [key] and reserves the demand. Throws [IllegalArgumentException]
     * when there is nothing to write from: no pasted text and no page reading, or a text too short.
     */
    suspend fun request(key: String, pastedText: String? = null): Request {
        val row = demands.demandRow(key) ?: return Request.NotFound
        if (row.closure != null) return Request.Closed
        val text = pastedText?.trim()?.takeIf { it.isNotEmpty() }
        if (text == null) require(pages != null) { UseCaseMessages.DEMAND_TEXT_REQUIRED }
        else require(text.length >= DemandReplyLimits.MIN_REQUEST_CHARS) { UseCaseMessages.DEMAND_TEXT_TOO_SHORT }
        if (!running.add(key)) return Request.AlreadyRunning
        return Request.Accepted { reserved(key) { prepare(row, text, manual = true) } }
    }

    /** One automatic try from the page of the project, for the batch. Null when the demand is already being prepared. */
    internal suspend fun auto(row: DemandRow): DemandReplyState? {
        if (!running.add(row.demand.key)) return null
        return reserved(row.demand.key) { prepare(row, pasted = null, manual = false) }
    }

    private suspend fun reserved(key: String, block: suspend () -> DemandReplyState): DemandReplyState =
        try { block() } finally { running.remove(key) }

    /** One request, whatever happens: a reader that throws is a page that could not be read, never a reason to ask again. */
    private suspend fun readPage(row: DemandRow): DemandPageResult =
        try {
            checkNotNull(pages).read(row.demand)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DemandPageResult.Unreadable(shortReason(e))
        }

    /** The first line of the reason, cut short: an error of the model may quote what it was given. */
    private fun shortReason(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).lineSequence().first().trim().ifEmpty { e.javaClass.simpleName }.take(DemandReplyLimits.ERROR_CHARS)

    private suspend fun prepare(row: DemandRow, pasted: String?, manual: Boolean): DemandReplyState {
        val key = row.demand.key
        val now = clock.instant()
        var unreadable: String? = null
        val (text, basis) = if (pasted != null) pasted to DemandReplyBasis.PASTED else {
            val page = pagesRead[key] ?: when {
                // One automatic read per demand: a page that gave nothing is not asked for again
                !manual && row.pageReadAt != null -> null
                else -> when (val result = readPage(row)) {
                    is DemandPageResult.Read -> { demands.markPageRead(key, now); result.page }
                    DemandPageResult.Gone -> { demands.markClosed(key, DemandClosure.GONE, now); return DemandReplyState.CLOSED }
                    is DemandPageResult.Unreadable -> {
                        log.warn("Page de la demande {} illisible : {}", key, result.reason)
                        demands.markPageRead(key, now)
                        unreadable = result.reason
                        null
                    }
                }
            }
            if (page != null && page.status != DemandPageStatus.OPEN) {
                val closure = if (page.status == DemandPageStatus.IN_PROGRESS) DemandClosure.IN_PROGRESS else DemandClosure.CLOSED
                demands.markClosed(key, closure, now)
                pagesRead.remove(key)
                return DemandReplyState.CLOSED
            }
            if (page == null || page.description.length < DemandReplyLimits.MIN_REQUEST_CHARS) {
                // The reason is kept only when the page could not be read: the batch tells a platform that blocks us
                // (stop asking for this pass) from a request that simply says too little (go on with the next one)
                demands.recordAttempt(key, DemandReplyOutcome.NO_TEXT, unreadable, counts = false, at = now)
                return DemandReplyState.NEEDS_TEXT
            }
            pagesRead[key] = page
            page.description to DemandReplyBasis.PAGE
        }
        val requestText = text.take(DemandReplyLimits.MAX_REQUEST_CHARS)
        return try {
            // What is looked up before writing: comparable apps, pages the request cites, web results
            val findings = research?.invoke(row.demand, requestText).orEmpty()
            val draft = writer.write(row.demand, requestText, findings)
            // Any other blocked reply is kept with its report for the owner to judge; an empty one is a failed try,
            // or the card would offer to copy nothing
            check(draft.body.isNotBlank()) { UseCaseMessages.DEMAND_REPLY_EMPTY }
            val cautions = DemandTraps.detect(row.demand.title + "\n" + requestText) + listOfNotNull(draft.caution?.trim()?.takeIf { it.isNotEmpty() }) +
                NamedApps.named(draft.body, findings.filter { it.kind == DemandFindingKind.APP }.map { it.summary }).map { UseCaseMessages.namedApp(it) }
            demands.saveReply(
                DemandReply(
                    demandKey = key, understanding = draft.understanding, angle = draft.angle, body = draft.body, cautions = cautions.distinct(),
                    referenceKey = draft.referenceKey, guardReport = draft.guardReport, basis = basis, createdAt = now.iso(),
                    research = findings.map { it.copy(excerpt = "") },
                ),
            )
            pagesRead.remove(key)
            DemandReplyState.READY
        } catch (e: CancellationException) {
            throw e
        } catch (e: AgentBudgetExceeded) {
            demands.recordAttempt(key, DemandReplyOutcome.BUDGET, shortReason(e), counts = false, at = now)
            DemandReplyState.FAILED
        } catch (e: Exception) {
            log.warn("Réponse impossible pour la demande $key", e)
            demands.recordAttempt(key, DemandReplyOutcome.WRITER_FAILED, shortReason(e), counts = true, at = now)
            DemandReplyState.FAILED
        }
    }
}
