package lab.doppio.bloom.core.usecase

import java.time.Clock
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.port.SendingModeRepository
import lab.doppio.bloom.core.port.SimulatedSendRepository
import lab.doppio.bloom.core.port.Transactions

/**
 * Run once at startup, before anything can be sent: compares DRY_RUN with the mode the database was last used in.
 *
 * Going live, nothing done in test mode may write to anyone: simulated sequences are closed (their contacts can be
 * started again, by hand), and approved emails go back to review, because they were approved while nothing could
 * leave. Going back to test mode only records the date. All of it is saved together or not at all.
 */
class SwitchSendingMode(
    private val modes: SendingModeRepository,
    private val simulations: SimulatedSendRepository,
    private val transactions: Transactions,
    private val clock: Clock,
    private val dryRun: Boolean,
) {
    data class Switched(val closedSequences: Int, val reopenedEmails: Int)

    /** Null when the mode did not change. */
    suspend operator fun invoke(): Switched? = transactions.atomically {
        val mode = if (dryRun) SendingMode.TEST else SendingMode.REAL
        if (modes.current().mode == mode) return@atomically null
        val switched = when (mode) {
            SendingMode.REAL -> Switched(simulations.closeSimulatedSequences(), simulations.reopenApprovedEmails())
            SendingMode.TEST -> Switched(0, 0)
        }
        modes.record(mode, clock.instant())
        switched
    }
}
