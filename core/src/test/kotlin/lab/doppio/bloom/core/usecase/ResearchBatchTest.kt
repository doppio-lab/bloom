package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Dossier
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.Researcher
import lab.doppio.bloom.core.scoring.ScoreBreakdown
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class ResearchBatchTest {
    private val start = WEDNESDAY_MORNING

    /** Best score first: 1, 2 and 3 have no dossier, the one of 4 is out of date. */
    private val accounts = FakeAccountRepository(listOf(1L to 90, 2L to 80, 3L to 70, 4L to 60).map { (id, score) -> row(id, score, if (id == 4L) start.minus(Duration.ofDays(30)) else null) })
    private val dossiers = mutableMapOf(4L to dossier(4))
    private val facts = object : FactRepository by FakeFactRepository() {
        override suspend fun dossier(accountId: AccountId): Dossier? = dossiers[accountId]
    }

    private fun row(id: Long, score: Int, refreshedAt: Instant?) = AccountRow(Account(id, "Compte $id"), score, 0, 0, 0, null, emptyList(), refreshedAt?.toString())
    private fun dossier(id: Long) = Dossier(id, "Résumé", emptyList(), "Angle", Offer.FORFAIT)

    /** Leaves what a finished research leaves: a dossier and a date. One that throws leaves nothing. */
    private inner class Agent(private val now: Instant, private val failures: Map<Long, Exception> = emptyMap()) : Researcher {
        val asked = mutableListOf<Long>()
        override suspend fun research(accountId: Long): ScoreBreakdown {
            asked += accountId
            failures[accountId]?.let { throw it }
            dossiers[accountId] = dossier(accountId)
            accounts.rows = accounts.rows.map { if (it.account.id == accountId) it.copy(refreshedAt = now.toString()) else it }
            return FakeResearcher().research(accountId)
        }
    }

    private suspend fun night(days: Long, failures: Map<Long, Exception> = emptyMap()): List<Long> {
        val now = start.plus(Duration.ofDays(days))
        val agent = Agent(now, failures)
        ResearchBatch(accounts, facts, ResearchOnce(agent), clockAt(now))()
        return agent.asked
    }

    @Test
    fun `le budget du jour atteint arrête le lot, et la nuit suivante reprend les comptes laissés`() = runTest {
        assertEquals(listOf(1L, 2L), night(0, failures = mapOf(2L to AgentBudgetExceeded("Budget du jour atteint"))), "nothing is asked for after the refusal")
        assertEquals(listOf(2L, 3L, 4L), night(1), "the refused account and the ones never reached, dossiers out of date included")
        assertEquals(emptyList(), night(2))
    }

    @Test
    fun `un compte en échec n'arrête pas le lot`() = runTest {
        assertEquals(listOf(1L, 2L, 3L, 4L), night(0, failures = mapOf(2L to IllegalStateException("HTTP 500 (ollama)"))))
        assertEquals(listOf(2L), night(1))
    }
}
