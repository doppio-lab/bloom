package lab.doppio.bloom.core.port

import java.time.Instant
import java.time.LocalDate

/** Scheduled jobs that must run once per period, across restarts and instances. */
interface JobRunRepository {
    /**
     * Claims a job for a period (a day, the Monday of a week, the 1st of a month). True only for the first
     * caller of that period, and again [RETRY_AFTER_MINUTES] after a run of that period failed or was interrupted.
     * [now] defaults to the clock.
     */
    suspend fun claimJob(name: String, period: LocalDate, now: Instant? = null): Boolean

    suspend fun finishJob(name: String, error: String? = null, now: Instant? = null)

    /**
     * Marks the runs that never finished as failed, so they are claimed again. Only for the instance that holds the
     * loops, before it starts any job: a run still open then belongs to a process that is gone. Returns how many.
     */
    suspend fun reconcileInterruptedJobs(now: Instant? = null): Int

    companion object {
        /** A failed job waits this long, so an outage does not make a paid job run at every tick. */
        const val RETRY_AFTER_MINUTES = 60L
    }
}
