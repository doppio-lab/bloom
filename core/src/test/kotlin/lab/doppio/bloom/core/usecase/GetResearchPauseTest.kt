package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Dossier
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.FactRepository
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GetResearchPauseTest {
    private val runs = FakeAgentRunRepository()
    private val accounts = FakeAccountRepository()

    /** The accounts asked about here, none has a dossier unless it is in [old]. */
    private val read = mutableListOf<AccountId>()
    private val old = mutableSetOf<AccountId>()
    private val facts = object : FactRepository by FakeFactRepository() {
        override suspend fun dossier(accountId: AccountId): Dossier? {
            read += accountId
            return if (accountId in old) Dossier(accountId, "Résumé", emptyList(), "Angle", Offer.FORFAIT) else null
        }
    }

    private fun account(id: Long, score: Int = 60, refreshedAt: Instant? = null) =
        AccountRow(Account(id, "Compte $id"), score, 0, 0, 0, null, emptyList(), refreshedAt?.toString())

    private suspend fun pause(limit: Long, now: Instant = WEDNESDAY_MORNING) =
        GetResearchPause(DailyTokenBudget(runs, limit, clockAt(now)), ResearchQueue(accounts, facts, clockAt(now)))()

    @Test
    fun `tant qu'il reste du budget, rien à dire et la file n'est pas lue`() = runTest {
        accounts.rows = listOf(account(1))
        runs.tokensToday = 999
        assertNull(pause(limit = 1_000))
        assertEquals(emptyList(), read)
    }

    @Test
    fun `sans limite, rien à dire quels que soient les tokens du jour`() = runTest {
        accounts.rows = listOf(account(1))
        runs.tokensToday = 50_000_000
        assertNull(pause(limit = DailyTokenBudget.NO_LIMIT))
    }

    @Test
    fun `budget atteint sans compte en attente`() = runTest {
        accounts.rows = listOf(account(1, score = 44))
        runs.tokensToday = 1_000
        assertEquals(ResearchPaused(accountsWaiting = 0, tokensUsed = 1_000, tokenBudget = 1_000), pause(limit = 1_000))
    }

    @Test
    fun `budget atteint avec un compte en attente`() = runTest {
        accounts.rows = listOf(account(1))
        runs.tokensToday = 1_250
        assertEquals(ResearchPaused(accountsWaiting = 1, tokensUsed = 1_250, tokenBudget = 1_000), pause(limit = 1_000))
    }

    @Test
    fun `toute la file est comptée, dossiers périmés compris et au-delà d'un lot`() = runTest {
        accounts.rows = (1L..30L).map { account(it) } + account(31, refreshedAt = WEDNESDAY_MORNING.minus(Duration.ofDays(15))) +
            account(32, refreshedAt = WEDNESDAY_MORNING.minus(Duration.ofDays(1)))
        old += listOf(31, 32)
        runs.tokensToday = 1_000
        assertEquals(31, pause(limit = 1_000)?.accountsWaiting)
    }

    @Test
    fun `le message disparaît quand le budget est relevé`() = runTest {
        runs.tokensToday = 1_000
        assertEquals(1_000, pause(limit = 1_000)?.tokenBudget)
        assertNull(pause(limit = 2_000))
    }

    /** Midnight in Paris, in winter (UTC+1) and in summer (UTC+2). */
    @Test
    fun `le jour commence à minuit à Paris`() = runTest {
        pause(limit = 1_000, now = Instant.parse("2026-11-04T22:59:00Z"))
        pause(limit = 1_000, now = Instant.parse("2026-11-04T23:01:00Z"))
        pause(limit = 1_000, now = Instant.parse("2026-07-01T09:00:00Z"))
        assertEquals(listOf("2026-11-03T23:00:00Z", "2026-11-04T23:00:00Z", "2026-06-30T22:00:00Z").map(Instant::parse), runs.askedSince)
    }
}
