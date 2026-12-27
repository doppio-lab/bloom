package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.Researcher
import lab.doppio.bloom.core.scoring.ScoreBreakdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ResearchOnceTest {
    /** A research that lasts until [gate] opens. */
    private class Slow : Researcher {
        val calls = mutableListOf<Long>()
        val gate = CompletableDeferred<Unit>()
        var failure: Exception? = null
        override suspend fun research(accountId: Long): ScoreBreakdown {
            calls += accountId
            failure?.let { throw it }
            gate.await()
            return FakeResearcher().research(accountId)
        }
    }

    @Test
    fun `deux recherches sur le même compte en même temps n'en font qu'une`() = runTest {
        val slow = Slow()
        val research = ResearchOnce(slow)
        val first = launch { assertTrue(research(1)) }
        runCurrent()
        assertFalse(research(1))
        val other = launch { assertTrue(research(2)) }
        slow.gate.complete(Unit)
        first.join(); other.join()
        assertEquals(listOf(1L, 2L), slow.calls)
        assertTrue(research(1), "once over, a human may ask again")
    }

    @Test
    fun `une recherche en échec libère le compte`() = runTest {
        val slow = Slow().apply { failure = IllegalStateException("model down") }
        val research = ResearchOnce(slow)
        repeat(2) { assertFailsWith<IllegalStateException> { research(1) } }
        assertEquals(2, slow.calls.size)
    }

    @Test
    fun `un second lot lancé pendant le premier ne refait pas les mêmes comptes`() = runTest {
        val slow = Slow()
        val rows = listOf(1L, 2L).map { AccountRow(Account(it, "Compte $it"), 60, 0, 0, 0, null, emptyList(), null) }
        val batch = ResearchBatch(ResearchQueue(FakeAccountRepository(rows), FakeFactRepository(), clockAt(WEDNESDAY_MORNING)), ResearchOnce(slow))
        val night = launch { batch() }
        runCurrent()
        batch()
        slow.gate.complete(Unit)
        night.join()
        assertEquals(listOf(1L, 2L), slow.calls)
    }
}
