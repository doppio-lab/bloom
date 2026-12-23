package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.port.Transactions
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

/** One Exposed transaction around the block: the repositories it calls join it instead of opening their own. */
class ExposedTransactions : Transactions {
    override suspend fun <T> atomically(block: suspend () -> T): T = withContext(Dispatchers.IO) { suspendTransaction { block() } }
}
