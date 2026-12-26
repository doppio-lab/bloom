package lab.doppio.bloom.data.persistence.draft

import java.time.Instant
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.port.SendingModeRepository
import lab.doppio.bloom.data.persistence.dbQuery
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

class ExposedSendingModeRepository : SendingModeRepository {

    override suspend fun current(): SendingModeState = dbQuery {
        SendingModeTable.selectAll().firstOrNull()
            ?.let { SendingModeState(SendingMode.valueOf(it[SendingModeTable.mode]), it[SendingModeTable.since]) }
            ?: SendingModeState(SendingMode.TEST, null)
    }

    override suspend fun record(mode: SendingMode, since: Instant) {
        dbQuery { SendingModeTable.upsert { it[id] = ONLY_ROW; it[this.mode] = mode.name; it[this.since] = since } }
    }
}
