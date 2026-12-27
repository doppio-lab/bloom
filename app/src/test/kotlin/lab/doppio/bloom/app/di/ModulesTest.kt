package lab.doppio.bloom.app.di

import lab.doppio.bloom.agents.Llm
import lab.doppio.bloom.agents.RunTracker
import lab.doppio.bloom.app.config.BloomConfig
import lab.doppio.bloom.app.outreach.LoopIntervals
import lab.doppio.bloom.app.outreach.Scheduler
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.AppSearch
import lab.doppio.bloom.core.port.CitedPages
import lab.doppio.bloom.core.port.DemandPages
import lab.doppio.bloom.core.port.DemandResearchPlanner
import lab.doppio.bloom.core.port.WebSearch
import lab.doppio.bloom.core.usecase.ResearchDemand
import lab.doppio.bloom.data.sources.discovery.BraveSearchSource
import lab.doppio.bloom.core.port.DemandReplyWriter
import lab.doppio.bloom.core.port.Discovery
import lab.doppio.bloom.core.usecase.ListDemands
import lab.doppio.bloom.core.usecase.PrepareDemandReplies
import lab.doppio.bloom.core.usecase.PrepareDemandReply
import lab.doppio.bloom.data.sources.discovery.CodeurProjectPageSource
import lab.doppio.bloom.core.usecase.DailyTokenBudget
import lab.doppio.bloom.core.usecase.GetResearchPause
import lab.doppio.bloom.core.usecase.ResearchBatch
import lab.doppio.bloom.core.usecase.ResearchQueue
import kotlin.time.Duration.Companion.minutes
import lab.doppio.bloom.app.testConfig
import lab.doppio.bloom.app.web.ApiRoutes
import lab.doppio.bloom.app.web.DiscoveryRoutes
import lab.doppio.bloom.app.web.UnsubscribeRoutes
import lab.doppio.bloom.app.config.DiscoverySettings
import lab.doppio.bloom.app.config.LlmSettings
import lab.doppio.bloom.app.config.SendingConfig
import lab.doppio.bloom.app.config.ServerConfig
import lab.doppio.bloom.core.model.Mailbox
import lab.doppio.bloom.data.persistence.DbConfig
import lab.doppio.bloom.core.port.EmailFinder
import lab.doppio.bloom.core.port.JobOfferFacts
import lab.doppio.bloom.core.usecase.FindContactEmail
import lab.doppio.bloom.data.discovery.DiscoveryConfig
import lab.doppio.bloom.data.sources.facts.JobBoardSource
import lab.doppio.bloom.data.sources.discovery.CodeurSource
import lab.doppio.bloom.data.sources.facts.FranceTravailSource
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.test.verify.verify
import kotlinx.coroutines.isActive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The graph is checked twice: `verify()` reads the constructors of every module and fails on a missing
 * binding, and starting the real modules resolves every definition, so a lambda that asks for something
 * nobody declared fails here too, not at the first request.
 */
@OptIn(KoinExperimentalAPI::class)
class ModulesTest {
    private val everything = arrayOf(
        "FT_CLIENT_ID" to "ft-id", "FT_CLIENT_SECRET" to "ft-secret", "DROPCONTACT_API_KEY" to "dc-key", "GITHUB_TOKEN" to "gh",
    )

    /** Constructor parameters that no module declares: plain values and parts of the configuration. */
    private val values = listOf(
        ServerConfig::class, DbConfig::class, LlmSettings::class, SendingConfig::class, DiscoverySettings::class,
        DiscoveryConfig::class, Mailbox::class, LoopIntervals::class, kotlin.time.TimeSource.WithComparableMarks::class, String::class, Boolean::class, Int::class, Long::class, List::class,
        // Built inline by the definition that needs them, from the configuration
        JobBoardSource::class, CodeurSource::class, FranceTravailSource::class,
    )

    private fun allModules(config: BloomConfig): List<Module> = bloomModules(config)

    /** verify() checks one module at a time, so the layers are included in a single module. */
    private fun verified(config: BloomConfig) = module { includes(allModules(config)) }.verify(extraTypes = values)

    @Test
    fun `no definition has a missing binding, with every optional component on`() = verified(testConfig(*everything))

    @Test
    fun `no definition has a missing binding, with every optional component off`() = verified(testConfig())

    private fun resolveEverything(config: BloomConfig) {
        val app = koinApplication { modules(allModules(config)) }
        try {
            val koin = app.koin
            // The roots: what the server and the scheduler ask for
            listOf(ApiRoutes::class, DiscoveryRoutes::class, UnsubscribeRoutes::class, Scheduler::class, Llm::class, DemandReplyWriter::class, ListDemands::class).forEach {
                assertNotNull(koin.getOrNull<Any>(it), "${it.simpleName} resolves")
            }
        } finally {
            app.close()
            stopKoin()
        }
    }

    @Test
    fun `the real modules resolve with every optional component on`() {
        resolveEverything(testConfig(*everything))
    }

    @Test
    fun `the real modules resolve with every optional component off`() {
        resolveEverything(testConfig())
    }

    @Test
    fun `optional components are declared only when configured`() {
        val on = koinApplication { modules(allModules(testConfig(*everything))) }.koin
        assertNotNull(on.getOrNull<FranceTravailSource>())
        assertNotNull(on.getOrNull<JobOfferFacts>())
        assertNotNull(on.getOrNull<EmailFinder>())
        assertNotNull(on.getOrNull<FindContactEmail>())

        val off = koinApplication { modules(allModules(testConfig())) }.koin
        assertNull(off.getOrNull<FranceTravailSource>())
        assertNull(off.getOrNull<JobOfferFacts>())
        assertNull(off.getOrNull<EmailFinder>())
        assertNull(off.getOrNull<FindContactEmail>())
        assertTrue(off.getOrNull<Scheduler>() != null)
    }

    @Test
    fun `le lecteur de pages Codeur n'est déclaré que si le réglage l'active`() {
        // One application at a time: useCasesModule is a shared object, its singles live until the application closes
        fun <T> with(vararg extra: Pair<String, String>, block: (org.koin.core.Koin) -> T): T {
            val app = koinApplication { modules(allModules(testConfig(*extra))) }
            return try { block(app.koin) } finally { app.close(); stopKoin() }
        }
        with("CODEUR_READ_PROJECT_PAGES" to "false") { koin ->
            assertNull(koin.getOrNull<DemandPages>())
            assertTrue(!koin.get<PrepareDemandReply>().readsPages)
        }
        // The default: replies are prepared without anything to paste
        with { koin ->
            assertTrue(koin.getOrNull<DemandPages>() is CodeurProjectPageSource)
            assertTrue(koin.get<PrepareDemandReply>().readsPages)
        }
        // Without the Codeur source there is no demand to read a page for
        with("CODEUR_READ_PROJECT_PAGES" to "true", "DISCOVERY_SOURCES" to "bodacc") { koin ->
            assertNull(koin.getOrNull<DemandPages>())
            assertTrue(!koin.get<PrepareDemandReply>().readsPages)
        }
    }

    @Test
    fun `la recherche avant réponse a toujours l'App Store et les pages citées, le web seulement avec une clé`() {
        fun <T> with(vararg extra: Pair<String, String>, block: (org.koin.core.Koin) -> T): T {
            val app = koinApplication { modules(allModules(testConfig(*extra))) }
            return try { block(app.koin) } finally { app.close(); stopKoin() }
        }
        with { koin ->
            assertNotNull(koin.getOrNull<AppSearch>())
            assertNotNull(koin.getOrNull<CitedPages>())
            assertNotNull(koin.getOrNull<DemandResearchPlanner>())
            assertNull(koin.getOrNull<WebSearch>())
            val research = koin.get<ResearchDemand>()
            assertNotNull(privateField(research, "apps"))
            assertNotNull(privateField(research, "pages"))
            assertNull(privateField(research, "web"))
            assertNotNull(privateField(koin.get<PrepareDemandReply>(), "research"))
        }
        with("BRAVE_SEARCH_API_KEY" to "clé") { koin ->
            assertTrue(koin.getOrNull<WebSearch>() is BraveSearchSource)
            assertNotNull(privateField(koin.get<ResearchDemand>(), "web"))
        }
    }

    /** Logged at the start as it is: the client that was built says its name, not the setting. */
    @Test
    fun `le réglage choisit le moteur, et le LLM dit lequel tourne`() {
        for ((engine, provider) in listOf("koog", "spring").flatMap { engine -> listOf("anthropic", "ollama", "openai").map { engine to it } }) {
            val app = koinApplication { modules(allModules(testConfig("LLM_ENGINE" to engine, "LLM_PROVIDER" to provider, "LLM_MODEL" to "main", "LLM_MODEL_FAST" to "small"))) }
            try {
                assertEquals("$provider (principal : main, rapide : small, moteur : $engine)", app.koin.get<Llm>().describe())
            } finally {
                app.close()
                stopKoin()
            }
        }
    }

    @Test
    fun `the operating knobs reach the components`() {
        val config = testConfig(
            "RESEARCH_BATCH_SIZE" to "5", "RESEARCH_STALE_DAYS" to "21", "DISCOVERY_JOBS_WITHIN_DAYS" to "14",
            "DISCOVERY_LEADS_PER_SOURCE" to "11", "DISCOVERY_JOB_BOARD_LOOKUPS" to "12", "DISCOVERY_OFFICER_LOOKUPS" to "13",
            "DISCOVERY_RECHECK_DAYS" to "45", "LOOP_PLAN_MINUTES" to "1", "LOOP_SEND_MINUTES" to "3", "LOOP_REPLIES_MINUTES" to "4",
            "LOOP_PERIODIC_MINUTES" to "60", "MAX_PER_MAILBOX_PER_DAY" to "9", "DEMAND_REPLIES_PER_TICK" to "7",
            "LLM_DAILY_TOKEN_BUDGET" to "500000",
        )
        val app = koinApplication { modules(allModules(config)) }
        try {
            val koin = app.koin
            assertEquals(LoopIntervals(1.minutes, 3.minutes, 4.minutes, 60.minutes), koin.get<LoopIntervals>())
            assertEquals(9, koin.get<SendingPolicy>().maxPerMailboxPerDay)
            // The components keep their settings private: read them back
            assertEquals(LoopIntervals(1.minutes, 3.minutes, 4.minutes, 60.minutes), privateField(koin.get<Scheduler>(), "intervals"))
            val batch = koin.get<ResearchBatch>()
            assertEquals(5, privateField(batch, "batchSize"))
            assertEquals(21L, privateField(koin.get<ResearchQueue>(), "staleAfterDays"))
            assertEquals(500_000L, privateField(koin.get<DailyTokenBudget>(), "limit"))
            // What refuses a run and what the page shows are the same budget and the same queue
            val pause = koin.get<GetResearchPause>()
            assertSame(privateField(koin.get<RunTracker>(), "budget"), privateField(pause, "budget"))
            assertSame(privateField(batch, "queue"), privateField(pause, "queue"))
            val discoveryConfig = privateField(koin.get<Discovery>(), "config") as DiscoveryConfig
            assertEquals(14, discoveryConfig.jobsPublishedWithinDays)
            assertEquals(11, discoveryConfig.leadsPerSource)
            assertEquals(12, discoveryConfig.jobBoardLookupsPerRun)
            assertEquals(13, discoveryConfig.officerLookupsPerRun)
            assertEquals(45L, discoveryConfig.recheckAfterDays)
            assertEquals(7, privateField(koin.get<PrepareDemandReplies>(), "perTick"))
        } finally {
            app.close()
            stopKoin()
        }
    }

    private fun privateField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    @Test
    fun `closing Koin cancels the loops and the background scope`() {
        val app = koinApplication { modules(allModules(testConfig())) }
        val loops = app.koin.get<kotlinx.coroutines.CoroutineScope>(LOOPS)
        val background = app.koin.get<kotlinx.coroutines.CoroutineScope>(BACKGROUND)
        assertTrue(loops.isActive && background.isActive)
        app.close()
        assertTrue(!loops.isActive && !background.isActive)
    }
}
