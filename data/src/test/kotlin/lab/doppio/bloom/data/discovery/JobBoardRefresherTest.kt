package lab.doppio.bloom.data.discovery

import java.net.InetAddress
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.BoardProvider
import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.DiscoveryStateRepository
import lab.doppio.bloom.core.usecase.FakeAccountRepository
import lab.doppio.bloom.core.usecase.FakeDiscoveryStateRepository
import lab.doppio.bloom.core.usecase.FakeEventRepository
import lab.doppio.bloom.core.usecase.FakeFactRepository
import lab.doppio.bloom.data.sources.MockHttp
import lab.doppio.bloom.data.sources.MutableClock
import lab.doppio.bloom.data.sources.facts.CompanyRegistrySource
import lab.doppio.bloom.data.sources.facts.JobBoardSource
import lab.doppio.bloom.data.sources.html
import lab.doppio.bloom.data.sources.json

class JobBoardRefresherTest {
    private val now = Instant.parse("2026-10-10T20:00:00Z")
    private val board = BoardRef(BoardProvider.ASHBY, "acme")
    private val boardApi = "https://api.ashbyhq.com/posting-api/job-board/acme"
    private val publicDns: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.215.14")) }

    /** A site whose board only shows on the page its careers link leads to. */
    private val http = MockHttp { request ->
        when (request.url.host) {
            "acme.fr" -> html("""<a href="https://careers.acme.fr/">Carrières</a>""")
            "careers.acme.fr" -> html("""<script>{"url":"https:\/\/jobs.ashbyhq.com\/acme\/1"}</script>""")
            else -> json("""{"jobs":[]}""")
        }
    }

    private class State(var board: Pair<BoardRef?, Instant>?) : DiscoveryStateRepository by FakeDiscoveryStateRepository() {
        override suspend fun jobBoard(accountId: AccountId): Pair<BoardRef?, Instant>? = board
        override suspend fun saveJobBoard(accountId: AccountId, ref: BoardRef?) { board = ref to Instant.EPOCH }
    }

    private suspend fun refresh(state: State) {
        val accounts = FakeAccountRepository(listOf(AccountRow(Account(id = 7, name = "Acme", domain = "acme.fr"), 50, 20, 20, 10, null, emptyList(), null)))
        val clock = MutableClock(now)
        val ingest = AccountIngest(accounts, FakeEventRepository(), FakeFactRepository(), CompanyRegistrySource(http.client, clock))
        JobBoardRefresher(accounts, state, ingest, DiscoveryConfig()).refresh(JobBoardSource(http.client, clock, publicDns), now)
    }

    @Test
    fun `un compte dont le tableau est connu ne fait lire que ce tableau`() = runTest {
        refresh(State(board to now.minus(1, ChronoUnit.DAYS)))
        assertEquals(listOf(boardApi), http.urls)
    }

    @Test
    fun `un tableau trouvé par le lien carrières est retenu et lu comme les autres`() = runTest {
        val state = State(null)
        refresh(state)
        assertEquals(board, state.board?.first)
        assertEquals(listOf("https://acme.fr", "https://careers.acme.fr/", boardApi), http.urls)
    }
}
