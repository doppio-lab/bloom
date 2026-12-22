package lab.doppio.bloom.data.persistence

import kotlin.test.assertEquals
import java.time.Instant
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.job.ExposedJobRunRepository
import java.time.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JobRunRepositoryTest {
    private val jobs = ExposedJobRunRepository()

    @BeforeTest
    fun clean() = TestDatabase.reset()

    @Test
    fun `une tâche ne tourne qu'une fois par période, même après un redémarrage`() = runTest {
        val monday = LocalDate.parse("2026-10-12")
        assertTrue(jobs.claimJob("coach", monday))
        assertFalse(jobs.claimJob("coach", monday), "second claim in the same week")
        assertFalse(jobs.claimJob("coach", monday.minusWeeks(1)), "an older period never runs again")
        assertTrue(jobs.claimJob("coach", monday.plusWeeks(1)))
        assertTrue(jobs.claimJob("discovery", monday), "jobs are independent")
    }

    @Test
    fun `une seule instance tient le verrou des boucles`() {
        TestDatabase.reset()
        assertTrue(Db.tryHoldSingleInstanceLock())
        assertTrue(Db.tryHoldSingleInstanceLock(), "the holder keeps it")
        assertFalse(TestDatabase.otherSessionGetsInstanceLock())
    }

    @Test
    fun `une tâche en échec est reprise dans la même période, une heure plus tard`() = runTest {
        val day = LocalDate.parse("2026-10-12")
        val at = Instant.parse("2026-10-12T00:00:00Z")
        assertTrue(jobs.claimJob("discovery", day, at))
        jobs.finishJob("discovery", "HTTP 500", at)
        assertFalse(jobs.claimJob("discovery", day, at.plusSeconds(59 * 60)))
        assertTrue(jobs.claimJob("discovery", day, at.plusSeconds(60 * 60)))
        assertFalse(jobs.claimJob("discovery", day, at.plusSeconds(10 * 3600)), "running again, not failed")
        jobs.finishJob("discovery", now = at.plusSeconds(2 * 3600))
        assertFalse(jobs.claimJob("discovery", day, at.plusSeconds(20 * 3600)), "a success is final")
    }

    @Test
    fun `une tâche coupée par un arrêt est reprise, une tâche finie non`() = runTest {
        val day = LocalDate.parse("2026-10-12")
        val at = Instant.parse("2026-10-12T00:00:00Z")
        jobs.claimJob("research", day, at)
        jobs.claimJob("coach", day, at)
        jobs.finishJob("coach", now = at)
        assertEquals(1, jobs.reconcileInterruptedJobs(at.plusSeconds(60)))
        assertTrue(jobs.claimJob("research", day, at.plusSeconds(3660)))
        assertFalse(jobs.claimJob("coach", day, at.plusSeconds(3660)))
    }
}
