package lab.doppio.bloom.data.persistence

import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.core.discovery.SiteLinks
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.PageRead
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.usecase.GetOverview
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.account.ExposedAccountRepository
import lab.doppio.bloom.data.persistence.agentrun.ExposedAgentRunRepository
import lab.doppio.bloom.data.persistence.deal.ExposedDealRepository
import lab.doppio.bloom.data.persistence.discovery.ExposedDiscoveryStateRepository
import lab.doppio.bloom.data.persistence.draft.ExposedDraftRepository
import lab.doppio.bloom.data.persistence.draft.ExposedSendingModeRepository
import lab.doppio.bloom.data.persistence.event.EventsTable
import lab.doppio.bloom.data.persistence.event.ExposedEventRepository
import lab.doppio.bloom.data.persistence.event.ExposedPageReadRepository
import lab.doppio.bloom.data.persistence.fact.ExposedFactRepository
import lab.doppio.bloom.data.persistence.reply.ExposedReplyRepository
import lab.doppio.bloom.data.sources.MutableClock
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update

class PageReadRepositoryTest {
    private val accounts = ExposedAccountRepository()
    private val events = ExposedEventRepository()
    private val reads = ExposedPageReadRepository()
    private val boards = ExposedDiscoveryStateRepository()

    @BeforeTest
    fun clean() = TestDatabase.reset()

    private suspend fun account(name: String) = accounts.upsertAccount(Account(name = name, domain = "$name.fr"))

    /** A page whose text needs JavaScript: nothing before the cleaning, nothing after. */
    private fun script(url: String) = PageRead.of(url, 200, charsBefore = 0, charsAfter = 0)
    private fun full(url: String) = PageRead.of(url, 200, charsBefore = 3_000, charsAfter = 2_000)

    private suspend fun backdate(days: Long) = dbQuery {
        EventsTable.update({ EventsTable.type eq EventType.PAGE_READ.name }) { it[occurredAt] = Instant.now().minus(days, ChronoUnit.DAYS) }
    }

    @Test
    fun `une lecture est écrite dans le journal, sur son compte`() = runTest {
        reads.record(12, PageRead.of("https://acme.fr/?email=alex@acme.fr", 403))
        val row = dbQuery { EventsTable.selectAll().single().let { listOf(it[EventsTable.type], it[EventsTable.accountId], it[EventsTable.contactId], it[EventsTable.payload]) } }
        assertEquals(listOf<Any?>("PAGE_READ", 12L, null, """{"url":"https://acme.fr/","result":"REFUSED","status":403}"""), row)
    }

    @Test
    fun `la purge retire les lectures de plus de 90 jours, et rien d'autre du journal`() = runTest {
        val now = Instant.now()
        val recent = full("https://acme.fr/jobs")
        events.logEvent(EventType.ACCOUNT_RESEARCHED, accountId = 1)
        reads.record(1, full("https://acme.fr/"))
        dbQuery { EventsTable.update { it[occurredAt] = now.minus(91, ChronoUnit.DAYS) } }
        reads.record(1, recent)
        dbQuery { EventsTable.update({ EventsTable.payload eq recent.toJson() }) { it[occurredAt] = now.minus(89, ChronoUnit.DAYS) } }

        assertEquals(1, reads.purgeOldPageReads(now))

        val left = dbQuery { EventsTable.selectAll().map { it[EventsTable.type] to it[EventsTable.payload] }.toSet() }
        assertEquals(setOf("ACCOUNT_RESEARCHED" to "{}", "PAGE_READ" to recent.toJson()), left)
    }

    @Test
    fun `les lectures ne changent aucun chiffre du tableau de bord`() = runTest {
        val overview = GetOverview(
            events, ExposedDealRepository(), ExposedDraftRepository(), ExposedReplyRepository(), accounts, ExposedAgentRunRepository(),
            ExposedFactRepository(), SendingPolicy(), MutableClock(Instant.now()), dryRun = true, mailboxCount = 1,
            modes = ExposedSendingModeRepository(),
        )
        val id = account("acme")
        for (type in listOf(EventType.ACCOUNT_DISCOVERED, EventType.EMAIL_SENT, EventType.REPLY_RECEIVED, EventType.REPLY_POSITIVE)) events.logEvent(type, accountId = id)
        val before = overview(30)
        assertEquals(1, before.kpis.sent, "the events are in the period")
        val journal = events.eventsSince(Instant.EPOCH)

        reads.record(id, full("https://acme.fr/"))
        reads.record(id, script("https://acme.fr/jobs"))
        assertEquals(2, events.countEvents(EventType.PAGE_READ, Instant.EPOCH), "the reads are in the journal")

        assertEquals(before, overview(30))
        assertEquals(journal, events.eventsSince(Instant.EPOCH), "the coach and the dashboard read the journal without them")
    }

    // --- scripts/page-reads.sql -----------------------------------------------------------------------

    /** The answer of the file the README tells to run, as it is. */
    private suspend fun report(): Map<String, String?> = dbQuery {
        TransactionManager.current().exec(File("../scripts/page-reads.sql").readText(), explicitStatementType = StatementType.SELECT) { rs ->
            rs.next()
            (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getString(it) }
        }!!
    }

    @Test
    fun `la requête donne la part des comptes dont l'accueil ou la page carrières demande JavaScript`() = runTest {
        repeat(50) { n ->
            val id = account("acme$n")
            when {
                n < 5 -> reads.record(id, script("https://acme$n.fr"))
                // Both pages, twice: still one account
                n < 8 -> repeat(2) { reads.record(id, script("https://www.acme$n.fr/")); reads.record(id, script("https://jobs.acme$n.fr/")) }
                // The text was there before the cleaning: not a proof that a browser is needed
                n < 10 -> reads.record(id, PageRead.of("https://acme$n.fr/carrieres", 200, charsBefore = 200, charsAfter = 0))
                n < 14 -> reads.record(id, PageRead.of("https://acme$n.fr/", 403))
                n < 15 -> reads.record(id, PageRead.of("https://acme$n.fr/", null))
                // An empty page elsewhere on the site does not count
                else -> { reads.record(id, full("https://acme$n.fr/")); reads.record(id, script("https://acme$n.fr/produit")) }
            }
        }
        assertEquals(
            mapOf<String, String?>(
                "accounts" to "50", "need_javascript" to "8", "need_javascript_percent" to "16.0", "emptied_by_cleaning" to "2", "nearly_empty" to "10",
                "careers_pages_left_out" to "0", "refused" to "4", "unreadable" to "1", "verdict" to "15 % reached: Firecrawl is worth a trial",
            ),
            report(),
        )
    }

    @Test
    fun `la requête ne conclut pas sous 50 comptes, ni sur une base vide`() = runTest {
        assertEquals("fewer than 50 accounts: too early to tell", report()["verdict"])
        assertEquals("0", report()["accounts"])
        repeat(49) { reads.record(account("acme$it"), script("https://acme$it.fr/")) }
        assertEquals("fewer than 50 accounts: too early to tell", report()["verdict"])
        assertEquals("100.0", report()["need_javascript_percent"])
    }

    @Test
    fun `la requête dit non sous 15 pour cent`() = runTest {
        repeat(50) { reads.record(account("acme$it"), if (it < 7) script("https://acme$it.fr/") else full("https://acme$it.fr/")) }
        assertEquals("14.0", report()["need_javascript_percent"])
        assertEquals("under 15 %: Firecrawl is not needed", report()["verdict"])
    }

    @Test
    fun `la requête ne dit pas non quand des pages vidées par le nettoyage peuvent faire la différence`() = runTest {
        repeat(50) { n ->
            val url = "https://acme$n.fr/"
            reads.record(account("acme$n"), when {
                n < 5 -> script(url)
                n < 8 -> PageRead.of(url, 200, charsBefore = 900, charsAfter = 0)
                else -> full(url)
            })
        }
        assertEquals("10.0" to "8", report().let { it["need_javascript_percent"] to it["nearly_empty"] })
        assertEquals("undecided: look at the pages emptied by the cleaning first", report()["verdict"])
    }

    @Test
    fun `une zone principale vide compte comme JavaScript, et plus comme vidée par le nettoyage`() = runTest {
        repeat(50) { n ->
            val url = "https://acme$n.fr/"
            reads.record(account("acme$n"), if (n < 8) PageRead.of(url, 200, charsBefore = 1_839, charsAfter = 0, mainChars = 0) else full(url))
        }
        val answer = report()
        assertEquals(listOf("8", "0", "8"), listOf("need_javascript", "emptied_by_cleaning", "nearly_empty").map { answer[it] })
        assertEquals("15 % reached: Firecrawl is worth a trial", answer["verdict"])
    }

    @Test
    fun `une page carrières vide ne compte plus quand le tableau d'offres du compte est connu`() = runTest {
        repeat(50) { n ->
            val id = account("acme$n")
            reads.record(id, full("https://acme$n.fr/"))
            if (n >= 10) return@repeat
            boards.saveJobBoard(id, BoardRef(BoardProvider.ASHBY, "acme$n"))
            // Waiting for JavaScript or emptied by the cleaning, read once or twice: one page left out
            val careers = "https://careers.acme$n.fr/"
            if (n < 5) repeat(2) { reads.record(id, script(careers)) } else reads.record(id, PageRead.of(careers, 200, charsBefore = 900, charsAfter = 0))
        }
        val answer = report()
        assertEquals(
            listOf("50", "0", "0.0", "0", "0", "10"),
            listOf("accounts", "need_javascript", "need_javascript_percent", "emptied_by_cleaning", "nearly_empty", "careers_pages_left_out").map { answer[it] },
        )
        assertEquals("under 15 %: Firecrawl is not needed", answer["verdict"])
    }

    @Test
    fun `un tableau d'offres connu n'excuse que la page carrières, et un tableau cherché en vain n'excuse rien`() = runTest {
        val home = account("accueil")
        boards.saveJobBoard(home, BoardRef(BoardProvider.LEVER, "accueil"))
        reads.record(home, script("https://www.accueil.fr/"))
        reads.record(home, script("https://accueil.fr/jobs"))
        val searched = account("cherche")
        boards.saveJobBoard(searched, null)
        reads.record(searched, script("https://cherche.fr/jobs"))
        val never = account("jamais")
        reads.record(never, script("https://jamais.fr/jobs"))
        assertEquals(listOf("3", "3", "1"), report().let { r -> listOf("accounts", "need_javascript", "careers_pages_left_out").map { r[it] } })
    }

    @Test
    fun `la requête ne regarde que les quatorze derniers jours`() = runTest {
        reads.record(account("acme"), script("https://acme.fr/"))
        backdate(13)
        assertEquals("1", report()["accounts"])
        backdate(15)
        assertEquals("0", report()["accounts"])
    }

    @Test
    fun `la requête reconnaît les pages carrières comme l'agent`() = runTest {
        val pages = listOf(
            "https://acme.fr/carrieres", "https://acme.fr/fr/carrières", "https://acme.fr/en/careers", "https://acme.fr/recrutement", "https://acme.fr/job/12",
            "https://acme.fr/nous-rejoindre", "https://acme.fr/join-us", "https://acme.fr/hiring", "https://acme.fr/talents", "https://careers.acme.fr/", "https://jobs.acme.fr/a",
            "https://acme.fr/jobsite", "https://acme.fr/talentueux", "https://acme.fr/produit", "https://shop.acme.fr/", "https://acme.fr/fr",
        )
        val id = account("acme")
        val counted = pages.filter { url ->
            dbQuery { EventsTable.deleteAll() }
            reads.record(id, script(url))
            report()["accounts"] == "1"
        }
        assertEquals(pages.filter { SiteLinks.sections(listOf(it), 1).isNotEmpty() }, counted)
        // A company whose own name looks like a careers page: only the rest of the address counts
        dbQuery { EventsTable.deleteAll() }
        reads.record(account("job-emploi"), script("https://job-emploi.fr/produit"))
        assertEquals("0", report()["accounts"])
    }

    @Test
    fun `le seuil de la requête est celui de la règle`() = runTest {
        val limit = PageRead.NEARLY_EMPTY_CHARS
        reads.record(account("a"), PageRead.of("https://a.fr/", 200, charsBefore = limit - 1, charsAfter = 0))
        reads.record(account("b"), PageRead.of("https://b.fr/", 200, charsBefore = limit, charsAfter = 0))
        assertEquals("1" to "1", report().let { it["need_javascript"] to it["emptied_by_cleaning"] })
    }
}
