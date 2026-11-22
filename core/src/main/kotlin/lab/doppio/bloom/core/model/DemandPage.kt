package lab.doppio.bloom.core.model

/** Whether the project still takes offers, as its public page says. */
enum class DemandPageStatus { OPEN, IN_PROGRESS, CLOSED }

/**
 * The public page of a demand, read once. It holds what the client wrote, so it is never stored nor logged:
 * it lives in memory for the time it takes to write the reply.
 */
data class DemandPage(val title: String, val description: String, val status: DemandPageStatus, val offers: Int? = null)

sealed interface DemandPageResult {
    data class Read(val page: DemandPage) : DemandPageResult

    /** The project was removed from the platform. */
    data object Gone : DemandPageResult

    /** The page could not be fetched or understood: the owner pastes the text instead. */
    data class Unreadable(val reason: String) : DemandPageResult
}
