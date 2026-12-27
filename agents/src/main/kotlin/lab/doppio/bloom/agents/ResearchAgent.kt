package lab.doppio.bloom.agents

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountResearchedPayload
import lab.doppio.bloom.core.model.Dossier
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.guard.MessageGuard
import lab.doppio.bloom.core.model.latestPerTopic
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AppStoreFacts
import lab.doppio.bloom.core.port.PlayStoreFacts
import lab.doppio.bloom.core.port.CompanyRegistryFacts
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.JobOfferFacts
import lab.doppio.bloom.core.port.Researcher
import lab.doppio.bloom.core.port.WebPages
import lab.doppio.bloom.core.scoring.ScoreBreakdown
import lab.doppio.bloom.core.scoring.Scoring
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * Agent de recherche, en trois temps :
 *  1. Collecte déterministe (App Store, France Travail, annuaire) : faits et signaux sans LLM.
 *  2. Exploration du site par un agent outillé, qui ne peut garder que des citations vérifiées mot pour mot.
 *  3. Synthèse structurée du dossier (résumé, hypothèses reliées aux faits, angle, offre).
 * Puis recalcul du score, déterministe.
 */
class ResearchAgent(
    private val llm: Llm,
    private val accountRepo: AccountRepository,
    private val eventRepo: EventRepository,
    private val factRepo: FactRepository,
    private val tracker: RunTracker,
    private val appStore: AppStoreFacts,
    private val registry: CompanyRegistryFacts,
    private val jobs: JobOfferFacts?,
    private val web: WebPages,
    private val playStore: PlayStoreFacts? = null,
    private val clock: Clock = Clock.systemDefaultZone(),
) : Researcher {
    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun research(accountId: Long): ScoreBreakdown {
        val account = accountRepo.account(accountId) ?: error("Compte $accountId introuvable")

        // 1. Sources déterministes. Chaque source échoue isolément.
        val facts = mutableListOf<Fact>()
        val signals = mutableListOf<Signal>()
        account.iosAppId?.let { id ->
            attempt("App Store indisponible pour ${account.name}") { appStore.analyze(account.id, id, clock.instant()) }
                ?.let { facts += it.facts; signals += it.signals }
        }
        account.androidPackage?.let { pkg ->
            playStore?.let { p ->
                attempt("Google Play indisponible pour ${account.name}") { p.analyze(account.id, pkg, clock.instant()) }
                    ?.let { facts += it.facts; signals += it.signals }
            }
        }
        account.siren?.let { siren ->
            attempt("Annuaire indisponible") { registry.facts(account.id, siren) }?.let { facts += it }
        }
        jobs?.let { j ->
            attempt("France Travail indisponible") { j.mobileJobs(account.id, account.name, clock.instant()) }
                ?.let { facts += it.facts; signals += it.signals }
        }
        factRepo.saveFacts(facts)
        factRepo.saveSignals(signals)

        // 2. Exploration du site, outillée et vérifiée (seulement si le site est connu)
        val domain = account.domain
        if (domain != null) {
            val siteTools = SiteResearchTools(account.id, domain, web, clock)
            attempt("Exploration du site échouée pour ${account.name}") {
                tracker.track(AgentName.RESEARCH_EXPLORE, account.id, llm.research) {
                    ToolLoop(llm, llm.research, siteTools.specs, ResearchLimits.MAX_MODEL_CALLS)
                        .run(Prompts.researcher, Prompts.researchTask(account.name, domain))
                }
            }
            factRepo.saveFacts(siteTools.recorded)
            factRepo.saveSignals(siteTools.signals)
        }

        // 3. Synthèse
        val allFacts = factRepo.factsOf(account.id).latestPerTopic()
        if (allFacts.isNotEmpty()) synthesize(account, allFacts)

        val score = Scoring.score(account, factRepo.signalsOf(account.id), clock.instant(), factRepo.factsOf(account.id))
        accountRepo.saveScore(score)
        eventRepo.logEvent(EventType.ACCOUNT_RESEARCHED, accountId = account.id, payload = AccountResearchedPayload(score.total).toJson())
        return score
    }

    /**
     * A step that may fail alone: null, and the research goes on without it. Cancelled, or refused because the budget of
     * the day is spent, the research stops there: ended as a success, the account would pass for researched.
     */
    private suspend fun <T : Any> attempt(failure: String, step: suspend () -> T): T? = runCatching { step() }.onFailure {
        currentCoroutineContext().ensureActive()
        if (it is TokenBudgetExceeded) throw it
        log.warn(failure, it)
    }.getOrNull()

    @Serializable
    @SerialName("AccountDossier")
    @Described(OutputTexts.DOSSIER)
    data class DossierOutput(
        @Described(OutputTexts.DOSSIER_SUMMARY)
        val summary: String,
        @Described(OutputTexts.DOSSIER_HYPOTHESES)
        val hypotheses: List<Hypothesis>,
        @Described(OutputTexts.DOSSIER_ANGLE)
        val angle: String,
        @Described(OutputTexts.DOSSIER_OFFER)
        val offer: String,
        @Described(OutputTexts.DOSSIER_DISQUALIFIERS)
        val disqualifiers: List<String>,
    )

    @Serializable
    @SerialName("Hypothesis")
    data class Hypothesis(
        @Described(OutputTexts.HYPOTHESIS_STATEMENT)
        val statement: String,
        @Described(OutputTexts.HYPOTHESIS_FACT_IDS)
        val factIds: List<String>,
    )

    private suspend fun synthesize(account: Account, facts: List<Fact>) {
        val known = facts.associateBy { it.id }
        val output = tracker.track(AgentName.RESEARCH_SYNTHESIS, account.id, llm.research) {
            llm.structured<DossierOutput>(Prompts.synthesis, Prompts.synthesisInput(account, facts), llm.research)
        }
        val grounding = facts.joinToString(" ") { it.statement + " " + it.excerpt.orEmpty() }
        val hypotheses = provenHypotheses(output.hypotheses.filter { ungroundedNumbers(it.statement, grounding).isEmpty() }, known.keys)
        val summary = withoutUngroundedSentences(output.summary, grounding)
        // An angle with a number no fact carries is not kept: the best proven hypothesis stands in for it
        val angle = output.angle.takeIf { ungroundedNumbers(it, grounding).isEmpty() }
            ?: hypotheses.firstOrNull()?.let { MessageGuard.stripCitations(it) }.orEmpty()
        val offer = parseOffer(output.offer)
        factRepo.saveDossier(
            Dossier(
                accountId = account.id,
                summary = OutputTexts.disqualifiedSummary(summary, output.disqualifiers),
                hypotheses = hypotheses,
                angle = angle,
                offer = offer ?: Offer.DISCOVERY,
                noFit = offer == null,
            ),
        )
        if (offer == null) eventRepo.logEvent(EventType.DOSSIER_NO_FIT, accountId = account.id)
    }
}
