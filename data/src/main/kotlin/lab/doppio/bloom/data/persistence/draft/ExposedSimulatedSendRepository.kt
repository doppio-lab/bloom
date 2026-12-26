package lab.doppio.bloom.data.persistence.draft

import java.time.Clock
import java.time.Instant
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.SimulatedSendRepository
import lab.doppio.bloom.data.persistence.dbQuery
import lab.doppio.bloom.data.persistence.sequence.EnrollmentsTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class ExposedSimulatedSendRepository(private val clock: Clock = Clock.systemDefaultZone()) : SimulatedSendRepository {

    override suspend fun recordSimulated(draft: Draft, mailbox: String?, now: Instant?): Boolean = dbQuery {
        val at = now ?: clock.instant()
        val simulated = DraftsTable.update({ (DraftsTable.id eq draft.id) and (DraftsTable.status eq DraftStatus.APPROVED.name) }) {
            it[status] = DraftStatus.SIMULATED.name; it[simulatedAt] = at; it[this.mailbox] = mailbox; it[nextAttemptAt] = null; it[lastError] = null
        } > 0
        if (simulated) {
            EnrollmentsTable.update({ EnrollmentsTable.id eq draft.enrollmentId }) { it[nextStep] = draft.stepIndex + 1; it[lastActionAt] = at }
        }
        simulated
    }

    override suspend fun isSimulated(enrollmentId: Long): Boolean = dbQuery {
        DraftsTable.selectAll().where { (DraftsTable.enrollmentId eq enrollmentId) and (DraftsTable.status eq DraftStatus.SIMULATED.name) }.any()
    }

    override suspend fun simulatedEnrollmentIds(): Set<Long> = dbQuery { simulatedIds() }

    private fun simulatedIds(): Set<Long> =
        DraftsTable.select(DraftsTable.enrollmentId).where { DraftsTable.status eq DraftStatus.SIMULATED.name }.map { it[DraftsTable.enrollmentId] }.toSet()

    override suspend fun closedContactIds(): Set<ContactId> = dbQuery {
        EnrollmentsTable.select(EnrollmentsTable.contactId).where { EnrollmentsTable.status eq EnrollmentStatus.STOPPED_SIMULATION.name }
            .map { it[EnrollmentsTable.contactId] }.toSet()
    }

    override suspend fun simulatedTodayBy(mailbox: String, since: Instant): Int = dbQuery {
        DraftsTable.selectAll().where { (DraftsTable.mailbox eq mailbox) and (DraftsTable.simulatedAt greaterEq since) }.count().toInt()
    }

    override suspend fun lastSimulatedAt(mailbox: String): Instant? = dbQuery {
        DraftsTable.selectAll().where { DraftsTable.mailbox eq mailbox }.orderBy(DraftsTable.simulatedAt, SortOrder.DESC_NULLS_LAST).limit(1)
            .firstOrNull()?.get(DraftsTable.simulatedAt)
    }

    override suspend fun simulatedMailboxOf(enrollmentId: Long): String? = dbQuery {
        DraftsTable.selectAll()
            .where { (DraftsTable.enrollmentId eq enrollmentId) and (DraftsTable.status eq DraftStatus.SIMULATED.name) and (DraftsTable.channel eq Channel.EMAIL.name) }
            .orderBy(DraftsTable.simulatedAt, SortOrder.DESC_NULLS_LAST).limit(1).firstOrNull()?.get(DraftsTable.mailbox)
    }

    override suspend fun closeSimulatedSequences(): Int = dbQuery {
        val ids = simulatedIds()
        val closed = EnrollmentsTable.update({ (EnrollmentsTable.id inList ids) and (EnrollmentsTable.status inList CLOSABLE) }) {
            it[status] = EnrollmentStatus.STOPPED_SIMULATION.name
        }
        DraftsTable.update({ (DraftsTable.enrollmentId inList ids) and (DraftsTable.status inList DraftRepository.UNDECIDED.map { it.name }) }) {
            it[status] = DraftStatus.REJECTED.name; it[decidedAt] = clock.instant()
        }
        closed
    }

    override suspend fun reopenApprovedEmails(): Int = dbQuery {
        DraftsTable.update({ (DraftsTable.status eq DraftStatus.APPROVED.name) and (DraftsTable.channel eq Channel.EMAIL.name) }) {
            it[status] = DraftStatus.PENDING_REVIEW.name; it[decidedAt] = null; it[sendAttempts] = 0; it[nextAttemptAt] = null; it[lastError] = null
        }
    }

    private companion object {
        /** A sequence that ended for a reason of its own (opt-out, stopped by hand) keeps it. */
        val CLOSABLE = listOf(EnrollmentStatus.ACTIVE, EnrollmentStatus.PAUSED, EnrollmentStatus.COMPLETED).map { it.name }
    }
}
