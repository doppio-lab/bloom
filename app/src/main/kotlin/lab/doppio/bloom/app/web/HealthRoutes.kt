package lab.doppio.bloom.app.web

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import kotlinx.coroutines.withTimeoutOrNull
import lab.doppio.bloom.app.outreach.Scheduler
import lab.doppio.bloom.core.port.DatabaseCheck

/** Public health check: "ok", or 503 and the part that is down. The container check greps "ok" and the probes read the status. */
class HealthRoutes(private val database: DatabaseCheck, private val scheduler: Scheduler) {
    fun mount(parent: Route) {
        parent.get("/health") { call.answer() }
        // Uptime probes often check with HEAD
        parent.head("/health") { call.answer() }
    }

    private suspend fun ApplicationCall.answer() {
        val down = when {
            withTimeoutOrNull(DATABASE_TIMEOUT_MS) { database.reachable() } != true -> "database"
            scheduler.stalled() -> "loops"
            else -> null
        }
        respondText(down ?: "ok", status = if (down == null) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable)
    }

    private companion object {
        const val DATABASE_TIMEOUT_MS = 5_000L
    }
}
