package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.Enrollment
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.model.Sequence
import lab.doppio.bloom.core.model.SequenceStep
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.port.Drafter
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlanDraftsTest {
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val replies = FakeReplyRepository()
    private val events = FakeEventRepository()
    private val writer = FakeDrafter()
    private val contact = contacts.add()
    private val enrollment get() = sequences.enrollments.values.first()

    private fun plan() = PlanDrafts(sequences, drafts, contacts, replies, events, writer, StopContactSequences(sequences), SendingPolicy(), clockAt(WEDNESDAY_MORNING))

    @BeforeTest
    fun setUp() {
        sequences.sequences += emailSequence()
        sequences.addEnrollment(contact.id)
    }

    @Test
    fun `a due step is handed to the writer`() = runTest {
        plan()()
        assertEquals(listOf(enrollment.id to 0), writer.calls)
    }

    @Test
    fun `a drafted step is held until the start of its due day`() = runTest {
        plan()()
        // Step 0 has no delay: due the day the enrollment was made (Sunday 1 Nov 2026, Paris time)
        assertEquals(mapOf(1L to Instant.parse("2026-10-31T23:00:00Z")), drafts.sendAfter)
    }

    @Test
    fun `a step that already has an open draft is not written twice`() = runTest {
        drafts.add(enrollment.id, DraftStatus.PENDING_REVIEW, step = 0)
        plan()()
        assertTrue(writer.calls.isEmpty())
    }

    @Test
    fun `a suppressed contact stops its sequences instead of being written to`() = runTest {
        replies.suppressed[contact.email!!] = "opposition"
        plan()()
        assertTrue(writer.calls.isEmpty())
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.status(enrollment.id))
    }

    @Test
    fun `three rejections of the same step stop the sequence`() = runTest {
        drafts.rejections[enrollment.id to 0] = 3
        plan()()
        assertTrue(writer.calls.isEmpty())
        assertEquals(EnrollmentStatus.STOPPED_MANUAL, sequences.status(enrollment.id))
        assertEquals(listOf(EventType.ENROLLMENT_STOPPED_REJECTIONS), events.types)
    }

    @Test
    fun `two rejections still get a new draft`() = runTest {
        drafts.rejections[enrollment.id to 0] = 2
        plan()()
        assertEquals(1, writer.calls.size)
    }

    @Test
    fun `a writer failure backs off for 10 minutes then doubles`() = runTest {
        val plan = plan()
        writer.failure = RuntimeException("llm down")
        plan(WEDNESDAY_MORNING)
        writer.failure = null
        plan(WEDNESDAY_MORNING.plusSeconds(9 * 60)) // still backing off
        assertTrue(writer.calls.isEmpty())
        writer.failure = RuntimeException("llm down")
        plan(WEDNESDAY_MORNING.plusSeconds(10 * 60)) // retried, fails again: wait 20 min
        writer.failure = null
        plan(WEDNESDAY_MORNING.plusSeconds(29 * 60))
        assertTrue(writer.calls.isEmpty())
        plan(WEDNESDAY_MORNING.plusSeconds(31 * 60))
        assertEquals(1, writer.calls.size)
    }

    /** Counts what it is asked for, refusals and failures included. */
    private class Asked(var failure: Exception?) : Drafter {
        val enrollments = mutableListOf<Long>()
        override suspend fun draft(enrollment: Enrollment, sequence: Sequence, step: SequenceStep): Long {
            enrollments += enrollment.id
            failure?.let { throw it }
            return enrollment.id
        }
    }

    private val spent = AgentBudgetExceeded("Budget du jour atteint")

    private fun plan(writer: Drafter) = PlanDrafts(sequences, drafts, contacts, replies, events, writer, StopContactSequences(sequences), SendingPolicy(), clockAt(WEDNESDAY_MORNING))
    private fun minutes(n: Long) = WEDNESDAY_MORNING.plusSeconds(n * 60)

    @Test
    fun `le budget du jour atteint n'est pas un échec, les brouillons sont écrits à la première passe après son retour`() = runTest {
        val second = sequences.addEnrollment(contacts.add("paul@client.test").id)
        val writer = Asked(spent)
        val plan = plan(writer)
        for (n in 0L..50L step 10) plan(minutes(n))
        assertEquals(List(6) { enrollment.id }, writer.enrollments, "one question per pass, at every pass")

        writer.enrollments.clear()
        writer.failure = null
        plan(minutes(60))
        assertEquals(listOf(enrollment.id, second.id), writer.enrollments)
    }

    @Test
    fun `après un refus de budget, la passe ne demande plus rien au rédacteur mais clôt les séquences à clore`() = runTest {
        sequences.addEnrollment(contacts.add("paul@client.test").id)
        val finished = sequences.addEnrollment(contacts.add("lea@client.test").id, nextStep = 5)
        val opposed = sequences.addEnrollment(contacts.add("max@client.test").id)
        replies.suppressed["max@client.test"] = "opposition"
        val writer = Asked(spent)

        plan(writer)()

        assertEquals(listOf(enrollment.id), writer.enrollments)
        assertEquals(EnrollmentStatus.COMPLETED, sequences.status(finished.id))
        assertEquals(EnrollmentStatus.STOPPED_UNSUBSCRIBE, sequences.status(opposed.id))
    }

    @Test
    fun `un refus de budget laisse l'attente d'un échec ordinaire comme elle est`() = runTest {
        val writer = Asked(RuntimeException("llm down"))
        val plan = plan(writer)
        suspend fun asked(at: Long, failure: Exception): Boolean {
            writer.enrollments.clear()
            writer.failure = failure
            plan(minutes(at))
            return writer.enrollments.isNotEmpty()
        }
        val down = RuntimeException("llm down")
        assertTrue(asked(0, down)) // first failure: wait 10 min
        assertTrue(asked(10, spent))
        assertTrue(asked(20, down), "the refusal added no wait")
        assertFalse(asked(39, down), "second failure, not third: wait 20 min")
        assertTrue(asked(40, down))
    }

    @Test
    fun `a finished sequence is marked completed`() = runTest {
        sequences.enrollments[enrollment.id] = enrollment.copy(nextStep = 5)
        plan()()
        assertEquals(EnrollmentStatus.COMPLETED, sequences.status(enrollment.id))
    }
}
