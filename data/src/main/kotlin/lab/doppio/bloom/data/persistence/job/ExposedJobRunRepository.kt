package lab.doppio.bloom.data.persistence.job

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.port.JobRunRepository
import lab.doppio.bloom.data.persistence.dbQuery
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

class ExposedJobRunRepository(private val clock: Clock = Clock.systemDefaultZone()) : JobRunRepository {

    override suspend fun claimJob(name: String, period: LocalDate, now: Instant?): Boolean = dbQuery {
        val at = now ?: clock.instant()
        JobRunsTable.upsert(
            onUpdate = { it[JobRunsTable.period] = period; it[JobRunsTable.startedAt] = at; it[JobRunsTable.finishedAt] = null; it[JobRunsTable.error] = null },
            where = {
                (JobRunsTable.period less period) or
                    ((JobRunsTable.period eq period) and JobRunsTable.error.isNotNull() and
                        (JobRunsTable.finishedAt lessEq at.minus(JobRunRepository.RETRY_AFTER_MINUTES, ChronoUnit.MINUTES)))
            },
        ) {
            it[this.name] = name; it[this.period] = period; it[startedAt] = at
        }.insertedCount > 0
    }

    override suspend fun finishJob(name: String, error: String?, now: Instant?) {
        val at = now ?: clock.instant()
        dbQuery { JobRunsTable.update({ JobRunsTable.name eq name }) { it[finishedAt] = at; it[this.error] = error?.take(Limits.ERROR_TEXT_CHARS) } }
    }

    override suspend fun reconcileInterruptedJobs(now: Instant?): Int = dbQuery {
        JobRunsTable.update({ JobRunsTable.finishedAt.isNull() }) { it[finishedAt] = now ?: clock.instant(); it[error] = INTERRUPTED }
    }

    private companion object {
        const val INTERRUPTED = "Interrompue par un arrêt de Bloom"
    }
}
