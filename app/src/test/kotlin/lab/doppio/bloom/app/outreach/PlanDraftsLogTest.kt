package lab.doppio.bloom.app.outreach

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.AgentBudgetExceeded
import lab.doppio.bloom.core.usecase.FakeContactRepository
import lab.doppio.bloom.core.usecase.FakeDraftRepository
import lab.doppio.bloom.core.usecase.FakeDrafter
import lab.doppio.bloom.core.usecase.FakeEventRepository
import lab.doppio.bloom.core.usecase.FakeReplyRepository
import lab.doppio.bloom.core.usecase.FakeSequenceRepository
import lab.doppio.bloom.core.usecase.PlanDrafts
import lab.doppio.bloom.core.usecase.StopContactSequences
import lab.doppio.bloom.core.usecase.WEDNESDAY_MORNING
import lab.doppio.bloom.core.usecase.clockAt
import lab.doppio.bloom.core.usecase.emailSequence
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a planning pass logs when the writer gives nothing. Here and not in core, which has no log to read. */
class PlanDraftsLogTest {
    /** The warnings of one pass over three drafts due. */
    private fun warnings(failure: Exception): List<ILoggingEvent> {
        val sequences = FakeSequenceRepository().apply { this.sequences += emailSequence() }
        val contacts = FakeContactRepository()
        repeat(3) { sequences.addEnrollment(contacts.add("p$it@client.test").id) }
        val plan = PlanDrafts(
            sequences, FakeDraftRepository(), contacts, FakeReplyRepository(), FakeEventRepository(), FakeDrafter(failure),
            StopContactSequences(sequences), SendingPolicy(), clockAt(WEDNESDAY_MORNING),
        )
        val logger = LoggerFactory.getLogger(PlanDrafts::class.java) as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(lines)
        try { runTest { plan() } } finally { logger.detachAppender(lines) }
        return lines.list.filter { it.level.isGreaterOrEqual(Level.WARN) }
    }

    @Test
    fun `le budget atteint donne une seule ligne, avec le nombre de brouillons en attente`() {
        val line = warnings(AgentBudgetExceeded("Budget de 1000 tokens du jour atteint")).single()
        assertEquals("Rédaction arrêtée, 3 brouillon(s) en attente : Budget de 1000 tokens du jour atteint", line.formattedMessage)
        assertNull(line.throwableProxy, "expected, so no stack trace")
    }

    @Test
    fun `un échec du rédacteur garde une ligne par brouillon, avec sa trace`() {
        val lines = warnings(IllegalStateException("HTTP 500 (ollama)"))
        assertEquals((1..3).map { "Brouillon impossible pour l'inscription $it (1 échec(s), nouvel essai dans 10 min)" }, lines.map { it.formattedMessage })
        lines.forEach { assertNotNull(it.throwableProxy) }
    }
}
