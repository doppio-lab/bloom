package lab.doppio.bloom.core.model

import java.time.Instant

/** TEST: emails are simulated (DRY_RUN=true). REAL: they leave. The enum name is the string stored in the database. */
enum class SendingMode { TEST, REAL }

/** The mode the database was last used in, and when it changed. [since] is null when it never did. */
data class SendingModeState(val mode: SendingMode, val since: Instant?)
