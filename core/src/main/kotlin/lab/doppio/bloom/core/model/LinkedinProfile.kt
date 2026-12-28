package lab.doppio.bloom.core.model

import java.net.URI

/**
 * The address of a LinkedIn page, opened by the user from the dashboard. The host itself is checked: an address that
 * only mentions linkedin.com would open another site under the name of LinkedIn.
 */
object LinkedinProfile {
    private const val HOST = "linkedin.com"
    private const val SCHEME = "https"

    /** What the dashboard shows when an address is refused. */
    const val INVALID = "Le profil LinkedIn doit être une adresse https sur linkedin.com"

    /** The address trimmed, or null when [raw] is not an https address on linkedin.com or one of its subdomains. */
    fun normalize(raw: String?): String? {
        val s = raw?.trim() ?: return null
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals(SCHEME, ignoreCase = true) || uri.rawUserInfo != null) return null
        if (host != HOST && !host.endsWith(".$HOST")) return null
        return SCHEME + s.drop(SCHEME.length)
    }

    /** Null for a blank value (no profile known), the address for a valid one, [IllegalArgumentException] for anything else. */
    fun orNull(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return requireNotNull(normalize(raw)) { INVALID }
    }
}
