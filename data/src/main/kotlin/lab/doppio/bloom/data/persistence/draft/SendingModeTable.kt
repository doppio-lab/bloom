package lab.doppio.bloom.data.persistence.draft

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestamp

/** A single row, [ONLY_ROW]. */
internal object SendingModeTable : Table("sending_mode") {
    const val ONLY_ROW = 1

    val id = integer("id").default(ONLY_ROW)
    val mode = text("mode")
    val since = timestamp("since").nullable()
    override val primaryKey = PrimaryKey(id)
}
