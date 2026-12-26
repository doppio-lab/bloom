package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SwitchSendingModeTest {
    private val drafts = FakeDraftRepository()
    private val sequences = FakeSequenceRepository()
    private val contacts = FakeContactRepository()
    private val modes = FakeSendingModeRepository()
    private val simulations = FakeSimulatedSendRepository(drafts, sequences)

    private fun startedWith(dryRun: Boolean) = SwitchSendingMode(modes, simulations, FakeTransactions(), clockAt(WEDNESDAY_MORNING), dryRun)

    private val simulated = sequences.addEnrollment(contacts.add().id, nextStep = 1).also { drafts.add(it.id, DraftStatus.SIMULATED) }
    private val followUp = drafts.add(simulated.id, DraftStatus.APPROVED, step = 1)
    private val waiting = sequences.addEnrollment(contacts.add(email = "joe@client.test").id)
    private val approved = drafts.add(waiting.id, DraftStatus.APPROVED)

    @Test
    fun `au premier démarrage en réel, les séquences simulées sont closes et les emails approuvés reviennent en validation`() = runTest {
        assertEquals(SwitchSendingMode.Switched(closedSequences = 1, reopenedEmails = 1), startedWith(dryRun = false)())
        assertEquals(EnrollmentStatus.STOPPED_SIMULATION, sequences.status(simulated.id))
        assertEquals(DraftStatus.REJECTED, drafts.status(followUp.id), "a follow-up to an email nobody received")
        assertEquals(EnrollmentStatus.ACTIVE, sequences.status(waiting.id))
        assertEquals(DraftStatus.PENDING_REVIEW, drafts.status(approved.id))
        assertEquals(SendingModeState(SendingMode.REAL, WEDNESDAY_MORNING), modes.state)
    }

    @Test
    fun `aux démarrages suivants en réel, rien ne change`() = runTest {
        val since = WEDNESDAY_MORNING.minusSeconds(3600)
        modes.state = SendingModeState(SendingMode.REAL, since)
        assertNull(startedWith(dryRun = false)())
        assertEquals(DraftStatus.APPROVED, drafts.status(approved.id))
        assertEquals(since, modes.state.since)
    }

    @Test
    fun `rester en mode test ne change rien`() = runTest {
        assertNull(startedWith(dryRun = true)())
        assertEquals(DraftStatus.APPROVED, drafts.status(approved.id))
        assertEquals(SendingModeState(SendingMode.TEST, null), modes.state)
    }

    @Test
    fun `revenir en mode test ne touche à aucune séquence, seule la date change`() = runTest {
        modes.state = SendingModeState(SendingMode.REAL, WEDNESDAY_MORNING.minusSeconds(3600))
        val note = drafts.add(waiting.id, DraftStatus.APPROVED, step = 1, channel = Channel.LINKEDIN)
        assertEquals(SwitchSendingMode.Switched(0, 0), startedWith(dryRun = true)())
        assertEquals(EnrollmentStatus.ACTIVE, sequences.status(simulated.id))
        assertEquals(listOf(DraftStatus.APPROVED, DraftStatus.APPROVED), listOf(approved, note).map { drafts.status(it.id) })
        assertEquals(SendingModeState(SendingMode.TEST, WEDNESDAY_MORNING), modes.state)
    }
}
