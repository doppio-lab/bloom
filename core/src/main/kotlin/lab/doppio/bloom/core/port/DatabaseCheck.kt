package lab.doppio.bloom.core.port

/** Whether the database answers, for the health check. */
interface DatabaseCheck {
    /** False when it does not answer in time. Never throws. */
    suspend fun reachable(): Boolean
}
