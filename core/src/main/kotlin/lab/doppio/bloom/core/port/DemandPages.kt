package lab.doppio.bloom.core.port

import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandPageResult

/**
 * Reads the public page of a demand on its platform. Optional: bound only when the owner turned page reading
 * on. One request per call, never retried by the implementation.
 */
interface DemandPages {
    suspend fun read(demand: Demand): DemandPageResult
}
