package lab.doppio.bloom.core.model

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Where the text of the request came from when the reply was written. */
@Serializable
enum class DemandReplyBasis { PAGE, PASTED }

/** Why the last try left no reply. */
@Serializable
enum class DemandReplyOutcome { NO_TEXT, WRITER_FAILED, BUDGET }

/** What the dashboard shows on a demand card. */
@Serializable
enum class DemandReplyState { PREPARING, READY, NEEDS_TEXT, CLOSED, FAILED }

/** Why a demand no longer takes offers on the platform. */
@Serializable
enum class DemandClosure { IN_PROGRESS, CLOSED, GONE }

/** Where a research finding comes from. */
@Serializable
enum class DemandFindingKind { APP, CITED_PAGE, WEB }

/**
 * What Bloom found before writing a reply: an existing app that answers the same need, a page the request cites,
 * a web result. [summary] and [url] are kept with the reply so the owner can check the source. [excerpt] is the
 * content shown to the writer: it lives for the time of the writing and is never stored.
 */
@Serializable
data class DemandFinding(
    val kind: DemandFindingKind,
    val summary: String,
    val url: String? = null,
    @Transient val excerpt: String = "",
)

/**
 * The reply Bloom prepared for a demand. The owner copies [body] and pastes it on the platform: Bloom posts
 * nothing. The text of the request itself is never stored, only what was written from it.
 */
@Serializable
data class DemandReply(
    val demandKey: String,
    /** Who the client is and what they want, in one or two sentences. */
    val understanding: String,
    /** The one idea proposed to make this project succeed. */
    val angle: String,
    val body: String,
    /** What to know before pasting: traps spotted by the code, then what the model reported. */
    val cautions: List<String> = emptyList(),
    val referenceKey: String? = null,
    val guardReport: List<String> = emptyList(),
    val basis: DemandReplyBasis,
    val createdAt: String,
    /** What the research found and gave to the writer, with its sources. */
    val research: List<DemandFinding> = emptyList(),
)

/** What the writer hands back: the reply before the use case stores it. */
data class DemandReplyDraft(
    val understanding: String,
    val angle: String,
    val body: String,
    val caution: String? = null,
    val referenceKey: String? = null,
    val guardReport: List<String> = emptyList(),
)

/** What is remembered of the tries that left no reply, so a failing demand is not retried at every pass. */
data class DemandReplyAttempt(
    val attempts: Int = 0,
    val lastAt: Instant? = null,
    val outcome: DemandReplyOutcome? = null,
    val error: String? = null,
)
