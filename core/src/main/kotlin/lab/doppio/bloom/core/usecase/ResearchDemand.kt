package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.CancellationException
import lab.doppio.bloom.core.discovery.PublicUrls
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandFindingKind
import lab.doppio.bloom.core.model.DemandReplyLimits
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.AppSearch
import lab.doppio.bloom.core.port.CitedPages
import lab.doppio.bloom.core.port.DemandResearchPlanner
import lab.doppio.bloom.core.port.WebSearch
import org.slf4j.LoggerFactory

/**
 * What Bloom looks up before a reply is written, so the reply rests on more than the request: the apps that
 * already answer the same need, the pages the request cites, and web results when a search engine is configured.
 * The model only chooses the words to search; the code runs the searches, bounds them and keeps the sources.
 * Research never blocks the writing: a source that fails is skipped. Only a spent token budget goes up.
 */
class ResearchDemand(
    private val planner: DemandResearchPlanner,
    private val apps: AppSearch? = null,
    private val web: WebSearch? = null,
    private val pages: CitedPages? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    suspend operator fun invoke(demand: Demand, requestText: String): List<DemandFinding> {
        val cited = PublicUrls.citedIn(requestText).filterNot { PublicUrls.host(it).endsWith(OWN_PLATFORM) }
            .take(DemandReplyLimits.MAX_CITED_PAGES).mapNotNull { url ->
                attempt("page citée") { pages?.read(url, DemandReplyLimits.CITED_PAGE_CHARS) }?.let { page ->
                    DemandFinding(DemandFindingKind.CITED_PAGE, page.title.oneLine().take(DemandReplyLimits.SUMMARY_CHARS).ifEmpty { PublicUrls.host(url) }, url, page.text.oneLine().take(DemandReplyLimits.CITED_PAGE_CHARS))
                }
            }
        // The model is asked what to search only when something can run a search
        val plan = if (apps == null && web == null) null else attempt("plan de recherche", budgetGoesUp = true) { planner.plan(demand, requestText) }
        val found = plan?.appStoreQueries.orEmpty().queries(DemandReplyLimits.MAX_APP_QUERIES).flatMap { query ->
            attempt("App Store") { apps?.search(query, DemandReplyLimits.RESULTS_PER_QUERY) }.orEmpty()
        }.distinctBy { it.url }.take(DemandReplyLimits.FINDINGS_PER_KIND).map { app ->
            DemandFinding(
                DemandFindingKind.APP,
                UseCaseMessages.appFinding(app.name.oneLine().take(NAME_CHARS), app.seller?.oneLine()?.take(NAME_CHARS), app.rating, app.ratingCount).take(DemandReplyLimits.SUMMARY_CHARS),
                app.url, app.description.oneLine().take(DemandReplyLimits.EXCERPT_CHARS),
            )
        }
        val results = plan?.webQueries.orEmpty().queries(DemandReplyLimits.MAX_WEB_QUERIES).flatMap { query ->
            attempt("recherche web") { web?.search(query, DemandReplyLimits.RESULTS_PER_QUERY) }.orEmpty()
        }.filter { PublicUrls.isPublicHttps(it.url) }.distinctBy { it.url }.take(DemandReplyLimits.FINDINGS_PER_KIND).map { r ->
            // The summary kept with the reply is the site only: the result itself is shown to the writer and not stored
            DemandFinding(DemandFindingKind.WEB, PublicUrls.host(r.url).take(DemandReplyLimits.SUMMARY_CHARS), r.url, "${r.title.oneLine()} : ${r.snippet.oneLine()}".take(DemandReplyLimits.EXCERPT_CHARS))
        }
        // A page the request cites and a search result may be the same address: kept once, under the first kind
        return (found + cited + results).distinctBy { it.url ?: it.summary }
    }

    private suspend fun <T> attempt(what: String, budgetGoesUp: Boolean = false, block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AgentBudgetExceeded) {
            if (budgetGoesUp) throw e
            null
        } catch (e: Exception) {
            // The reason only: what was searched comes from a request, and a request is never logged
            log.warn("Recherche avant réponse, {} en échec : {}", what, e.javaClass.simpleName)
            null
        }

    /**
     * Searches as the code accepts them: one line, no email, address, site name or run of digits, then cut short,
     * each once. Checked before the cut, so a phone number cannot hide behind it. A person's name cannot be told
     * from any other word: only the prompt asks the model not to write one.
     */
    private fun List<String>.queries(max: Int): List<String> =
        map { it.oneLine() }.filterNot { contact.containsMatchIn(it) }
            .map { it.take(DemandReplyLimits.QUERY_CHARS).trim() }.filter { it.length >= MIN_QUERY_CHARS }.distinct().take(max)

    private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim()

    private companion object {
        const val OWN_PLATFORM = "codeur.com"
        const val MIN_QUERY_CHARS = 3
        const val NAME_CHARS = 80
        val contact = Regex(
            """@|https?://|www\.|\d{6,}|(?:\d{2,}[\s.-]+){2,}\d{2,}|\b[\w-]+\.(?:com|fr|net|org|io|co|eu|app|dev|be|ch|de|uk|info|biz)\b""",
            RegexOption.IGNORE_CASE,
        )
    }
}
