package lab.doppio.bloom.app.config

import java.net.URI
import lab.doppio.bloom.app.outreach.MailConfig

/** Values copied from .env.example that must never reach a running server. */
private val placeholders = setOf("change-me", "une-longue-chaine-aleatoire")

private const val MIN_SECRET_LENGTH = 16

/**
 * A boolean flag such as DRY_RUN. Only "true" and "false" are accepted: "yes", "1" or a trailing space
 * must stop the server rather than silently switch to real sending.
 */
internal fun parseFlag(name: String, value: String?, default: Boolean): Boolean = when (value) {
    null, "" -> default
    "true" -> true
    "false" -> false
    else -> error("$name doit valoir true ou false, pas « $value »")
}

/** A required secret: present, not blank, not an example value, and long enough to resist guessing. */
internal fun requireSecret(name: String, value: String?): String {
    require(!value.isNullOrBlank()) { "Variable d'environnement manquante : $name" }
    require(value !in placeholders) { "$name a encore sa valeur d'exemple : la remplacer, par exemple par openssl rand -hex 32" }
    require(value.length >= MIN_SECRET_LENGTH) { "$name doit faire au moins $MIN_SECRET_LENGTH caractères" }
    return value
}

/**
 * What must hold before a real email can leave. Without a mailbox nothing would be sent, silently; without a public
 * https address the unsubscribe link of every email would be dead.
 */
internal fun requireRealSendingReady(mail: MailConfig) {
    if (mail.dryRun) return
    check(mail.mailboxes.isNotEmpty()) { "DRY_RUN=false demande au moins une boîte d'envoi dans MAILBOXES" }
    check(isPublicHttps(mail.publicBaseUrl)) {
        "DRY_RUN=false demande une adresse https publique dans PUBLIC_BASE_URL (les liens de désinscription en dépendent), pas « ${mail.publicBaseUrl} »"
    }
}

/** https on a host name that can exist on the Internet: not an IP address, not a name of the local machine or network. */
private fun isPublicHttps(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    val named = '.' in host && host.any { it.isLetter() } && ':' !in host
    return uri.scheme.equals("https", ignoreCase = true) && named && LOCAL_SUFFIXES.none { host.endsWith(it) }
}

private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".internal")
