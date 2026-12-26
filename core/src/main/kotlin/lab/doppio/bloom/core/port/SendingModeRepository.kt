package lab.doppio.bloom.core.port

import java.time.Instant
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState

/** Remembers whether the database was last used to simulate or to send, so that going live is noticed at startup. */
interface SendingModeRepository {
    /** TEST, never changed, when nothing was recorded yet. */
    suspend fun current(): SendingModeState

    suspend fun record(mode: SendingMode, since: Instant)
}
