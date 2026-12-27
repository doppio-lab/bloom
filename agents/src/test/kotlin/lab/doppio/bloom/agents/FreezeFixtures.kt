package lab.doppio.bloom.agents

import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Deal
import lab.doppio.bloom.core.model.Dossier
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AgentRunRepository
import lab.doppio.bloom.core.port.AppStoreFacts
import lab.doppio.bloom.core.port.CompanyRegistryFacts
import lab.doppio.bloom.core.port.DealRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.WebPages
import lab.doppio.bloom.core.scoring.ScoreBreakdown
import java.time.Instant

const val HOME = "https://acme.fr/"
const val HOME_TEXT = "Notre équipe mobile recrute un développeur Android. Nous réécrivons notre application en 2027."
const val DOSSIER = """{"summary":"Acme recrute.","hypotheses":[],"angle":"Renfort mobile","offer":"FORFAIT","disqualifiers":[]}"""

/** A research on one account, with everything it saves kept in memory. */
class ResearchRun(
    script: ScriptedModel,
    known: List<Fact> = emptyList(),
    domain: String? = "acme.fr",
    web: WebPages = FakeWebPages(mapOf(HOME to HOME_TEXT)),
    val runs: AgentRunRepository = FakeAgentRunRepository(),
    dailyTokenBudget: Long = 0,
    llm: Llm = scriptedLlm(script),
) {
    val facts = known.toMutableList()
    val signals = mutableListOf<Signal>()
    val dossiers = mutableListOf<Dossier>()
    val scores = mutableListOf<ScoreBreakdown>()
    val events = FakeEventRepository()

    private val factRepo = object : FactRepository by FakeFactRepository(emptyList()) {
        override suspend fun saveFacts(facts: List<Fact>) { this@ResearchRun.facts += facts }
        override suspend fun saveSignals(signals: List<Signal>) { this@ResearchRun.signals += signals }
        override suspend fun factsOf(accountId: AccountId, maxAgeDays: Long): List<Fact> = facts.toList()
        override suspend fun signalsOf(accountId: AccountId, maxAgeDays: Long): List<Signal> = signals.toList()
        override suspend fun saveDossier(d: Dossier) { dossiers += d }
    }
    private val accounts = object : AccountRepository by FakeAccountRepository(listOf(Account(id = 1, name = "Acme", domain = domain))) {
        override suspend fun saveScore(s: ScoreBreakdown) { scores += s }
    }
    private val agent = ResearchAgent(
        llm = llm, accountRepo = accounts, eventRepo = events, factRepo = factRepo,
        tracker = RunTracker(runs, dailyTokenBudget = dailyTokenBudget, clock = fixedClock),
        appStore = object : AppStoreFacts { override suspend fun analyze(accountId: Long, appId: Long, now: Instant) = error("not used") },
        registry = object : CompanyRegistryFacts { override suspend fun facts(accountId: Long, siren: String) = error("not used") },
        jobs = null, web = web, clock = fixedClock,
    )

    suspend fun start(): ScoreBreakdown = agent.research(1)
}

val knownFact = Fact("a2", 1, FactKind.APP_REVIEW, "11 avis sur 30 mentionnent un crash au paiement", "https://itunes.apple.com/x", "2026-10-10T08:00:00Z")

/** The weekly coach on an empty pipeline. Keeps the start of the period of every event count it is asked for. */
class CoachRun(script: ScriptedModel, val runs: FakeAgentRunRepository = FakeAgentRunRepository(), llm: Llm = scriptedLlm(script)) {
    val countedSince = mutableListOf<Instant>()

    private val events = object : EventRepository by FakeEventRepository() {
        override suspend fun countEvents(type: EventType, since: Instant): Int { countedSince += since; return 7 }
    }
    private val deals = object : DealRepository {
        override suspend fun upsertDeal(d: Deal): Long = error("not used")
        override suspend fun deals(): List<Deal> = emptyList()
    }
    private val agent = WeeklyCoachAgent(
        llm, events, FakeAccountRepository(emptyList()), deals, FakeFactRepository(emptyList()), runs,
        RunTracker(runs, clock = fixedClock), fixedClock,
    )

    suspend fun start(): String = agent.weeklyMemo()
}
