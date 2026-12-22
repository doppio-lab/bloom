package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.port.DatabaseCheck

/** [DatabaseCheck] on a connection of the pool. */
class PostgresCheck : DatabaseCheck {
    override suspend fun reachable(): Boolean = withContext(Dispatchers.IO) { Db.answers() }
}
