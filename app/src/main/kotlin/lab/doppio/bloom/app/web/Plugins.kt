package lab.doppio.bloom.app.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.basic
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import kotlinx.serialization.json.Json
import java.sql.SQLException
import kotlin.time.Duration.Companion.minutes

/** Name of the Basic auth provider and of its rate limit, and the only user it accepts. */
internal const val ADMIN_AUTH = "admin"
private const val ADMIN_USER = "doppio"

/** Admin API requests allowed per minute: a dashboard session never gets close, a script gone wrong does. */
private const val ADMIN_REQUESTS_PER_MINUTE = 600

private const val COMPRESS_ABOVE_BYTES = 1024L

private val unsubscribeToken = Regex("^/u/[^/?]+")

/** Unsubscribe tokens identify a contact: they never reach the logs. */
internal fun maskedUri(uri: String) = uri.replace(unsubscribeToken, "/u/***")

internal fun Application.installCallLogging() {
    install(CallLogging) {
        // The format below is plain text, so the colours bring nothing. Left on, Ktor swaps System.out for a
        // Jansi stream while the server runs, which also takes the logs out of Gradle's test output capture.
        disableDefaultColors()
        format { call -> "${call.response.status()}: ${call.request.httpMethod.value} - ${maskedUri(call.request.uri)} in ${call.processingTimeMillis()}ms" }
    }
}

internal fun Application.installJson() {
    install(ContentNegotiation) { json(Json { encodeDefaults = true; ignoreUnknownKeys = true }) }
}

/** Text answers only: fonts are compressed already. The board and the overview are the large ones. */
internal fun Application.installCompression() {
    install(Compression) {
        gzip {
            minimumSize(COMPRESS_ABOVE_BYTES)
            matchContentType(ContentType.Text.Any, ContentType.Application.Json, ContentType.Application.JavaScript)
        }
    }
}

/** The page only loads its own files; its script and style are inline. No other site may show it in a frame. */
private const val CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; " +
    "img-src 'self' data: blob:; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"

internal fun Application.installSecurityHeaders() {
    install(createApplicationPlugin("SecurityHeaders") {
        onCall { call ->
            call.response.headers.append("Content-Security-Policy", CONTENT_SECURITY_POLICY)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.response.headers.append("Referrer-Policy", "no-referrer")
        }
    })
}

/** Postgres SQLSTATE of a violated unique constraint (duplicate contact email, second active enrollment...). */
private const val UNIQUE_VIOLATION = "23505"

/** How far down a cause chain an SQLException is looked for. */
private const val MAX_CAUSE_DEPTH = 10

/**
 * HTTP status and message for an exception. A client mistake (a refused value, a malformed body) is 400, a duplicate
 * is 409 (the unique index speaks for the business rule), anything else is an internal error whose details stay in the log.
 */
internal fun errorStatus(e: Throwable): Pair<HttpStatusCode, String> {
    val chain = generateSequence(e) { it.cause }.take(MAX_CAUSE_DEPTH)
    return when {
        e is IllegalArgumentException -> HttpStatusCode.BadRequest to (e.message ?: ApiMessages.INVALID_REQUEST)
        e is BadRequestException -> HttpStatusCode.BadRequest to ApiMessages.INVALID_REQUEST
        chain.any { it is SQLException && it.sqlState == UNIQUE_VIOLATION } -> HttpStatusCode.Conflict to ApiMessages.ALREADY_PRESENT
        else -> HttpStatusCode.InternalServerError to ApiMessages.INTERNAL_ERROR
    }
}

internal fun Application.installStatusPages() {
    install(StatusPages) {
        exception<Throwable> { call, e ->
            val (status, message) = errorStatus(e)
            if (status == HttpStatusCode.InternalServerError) this@installStatusPages.environment.log.error("Erreur", e)
            call.respond(status, mapOf("error" to message))
        }
    }
}

/** Basic auth for the dashboard and the shared rate limit that goes with it. */
internal fun Application.installAdminSecurity(adminPassword: ByteArray) {
    install(Authentication) {
        basic(ADMIN_AUTH) {
            realm = "Doppio Bloom"
            validate {
                // Constant-time compare: the response time says nothing about how much of the password matched
                val ok = java.security.MessageDigest.isEqual(it.password.toByteArray(), adminPassword)
                if (it.name == ADMIN_USER && ok) UserIdPrincipal(it.name) else null
            }
        }
    }
    // One shared budget for the dashboard: behind a proxy every request comes from the same address
    install(RateLimit) { register(RateLimitName(ADMIN_AUTH)) { rateLimiter(limit = ADMIN_REQUESTS_PER_MINUTE, refillPeriod = 1.minutes) } }
}
