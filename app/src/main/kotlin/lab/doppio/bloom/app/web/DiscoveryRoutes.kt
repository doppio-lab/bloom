package lab.doppio.bloom.app.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import lab.doppio.bloom.app.outreach.LeaderGate
import lab.doppio.bloom.core.discovery.CompanyNames
import lab.doppio.bloom.core.model.DiscoveryReport
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.DiscoveryStateRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.usecase.AddContact
import lab.doppio.bloom.core.usecase.BookEntry
import lab.doppio.bloom.core.usecase.ContactBook
import lab.doppio.bloom.core.usecase.FindContactEmail
import lab.doppio.bloom.core.usecase.GetResearchPause
import lab.doppio.bloom.core.usecase.ImportAccounts
import lab.doppio.bloom.core.usecase.ListDemands
import lab.doppio.bloom.core.usecase.ListToComplete
import lab.doppio.bloom.core.usecase.PrepareDemandReply
import lab.doppio.bloom.core.usecase.ResearchBatch
import lab.doppio.bloom.core.usecase.RunDiscovery
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("DiscoveryRoutes")

private val lenientJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/** Quoted, and never read as a formula by a spreadsheet: names and roles come from outside sources. */
internal fun csvCell(value: String): String =
    "\"" + (if (value.firstOrNull() in FORMULA_STARTS) "'$value" else value).replace("\"", "\"\"") + "\""

private val FORMULA_STARTS = setOf('=', '+', '-', '@', '\t', '\r')

private fun bookCsv(book: List<BookEntry>): String {
    val lines = listOf(ApiMessages.CSV_HEADER) + book.flatMap { e ->
        e.contacts.map { c -> listOf(e.name, c.contact.fullName, c.contact.role, c.contact.email.orEmpty(), c.contact.linkedinUrl.orEmpty(), ApiMessages.CSV_STATUS_CONTACT, c.contact.dataSource) } +
            e.officers.map { o -> listOf(e.name, o.fullName, o.role, "", "", ApiMessages.CSV_STATUS_SUGGESTION, o.sourceUrl) }
    }.map { cells -> cells.joinToString(";", transform = ::csvCell) }
    return "﻿" + lines.joinToString("\r\n")
}

/** Discovery, contact book and blacklist endpoints. Built by Koin (see webModule). */
class DiscoveryRoutes(
    private val runDiscovery: RunDiscovery,
    private val leader: LeaderGate,
    private val researchBatch: ResearchBatch,
    private val researchPause: GetResearchPause,
    private val eventRepo: EventRepository,
    private val toComplete: ListToComplete,
    private val addContact: AddContact,
    private val accountRepo: AccountRepository,
    private val discoveryState: DiscoveryStateRepository,
    private val contactBook: ContactBook,
    private val importAccounts: ImportAccounts,
    private val listDemands: ListDemands,
    private val prepareDemandReply: PrepareDemandReply,
    /** Null when no Dropcontact key is configured: contacts are then entered by hand. */
    private val findContactEmail: FindContactEmail?,
    /** Work that outlives the request that started it. */
    private val background: CoroutineScope,
) {
    fun mount(parent: Route) = parent.route("/api") {

        /** Lancer la découverte sans attendre la nuit. Elle tourne en tâche de fond (plusieurs minutes). */
        post("/discovery/run") {
            // Only the instance that runs the loops discovers: two runs at once would merge the same accounts twice
            if (!leader.isLeader) return@post call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to ApiMessages.NOT_LEADER))
            if (runDiscovery.running) return@post call.respond(HttpStatusCode.Conflict, mapOf("status" to ApiMessages.ALREADY_RUNNING))
            background.launch {
                runCatching { runDiscovery(); researchBatch() }
                    // Not active any more: the server is stopping, nothing failed
                    .onFailure { if (isActive) log.error("Découverte manuelle en échec", it) }
            }
            call.respond(HttpStatusCode.Accepted, mapOf("status" to ApiMessages.STARTED))
        }

        /** What the last discovery run found, per source, what failed or is switched off, and whether the research waits for the budget. */
        get("/discovery/last") {
            // Before any finished run, the line still says whether one is in progress and whether the budget is spent
            val (payload, at) = eventRepo.lastEvent(EventType.DISCOVERY_RUN) ?: return@get call.respond(LastDiscovery(running = runDiscovery.running, researchPaused = researchPause()))
            val report = runCatching { lenientJson.decodeFromString(DiscoveryReport.serializer(), payload) }.getOrDefault(DiscoveryReport())
            call.respond(LastDiscovery(at.toString(), runDiscovery.running, report.bySource, report.notes, researchPause()))
        }

        /** Comptes qui valent le coup mais à qui il manque la personne à contacter. */
        get("/to-complete") { call.respond(toComplete()) }

        post("/accounts/{id}/contacts") {
            val account = accountRepo.account(call.parameters["id"]!!.toLong()) ?: return@post call.respond(HttpStatusCode.NotFound)
            val req = call.receive<NewContactRequest>()
            val added = addContact(account, AddContact.Request(req.fullName, req.role, req.email, req.linkedinUrl, req.enroll, req.fromRegistry))
            val contact = added.contact
            if (contact.email != null) {
                return@post call.respond(HttpStatusCode.Created, NewContactResult(contact.id, added.enrolled, if (added.enrolled) ApiMessages.SEQUENCE_STARTED else ApiMessages.CONTACT_ADDED))
            }
            val finder = findContactEmail
                ?: return@post call.respond(HttpStatusCode.Created, NewContactResult(contact.id, false, ApiMessages.CONTACT_ADDED_NEEDS_EMAIL))
            // Recherche d'email en tâche de fond : Dropcontact répond en une à trois minutes
            background.launch {
                runCatching { finder(contact, account, req.enroll) }.onFailure { log.warn("Dropcontact en échec pour le contact ${contact.id}", it) }
            }
            call.respond(HttpStatusCode.Accepted, NewContactResult(contact.id, false, ApiMessages.CONTACT_ADDED_SEARCHING_EMAIL))
        }

        /**
         * Requests published on marketplaces, each with the reply prepared for it. Answered on the platform by the
         * owner, who pastes the reply: never turned into email sequences, and Bloom posts nothing.
         */
        get("/demands") { call.respond(listDemands()) }

        /** Prepares the reply to a demand, or prepares it again. It is written in the background (an LLM call). */
        post("/demands/reply") {
            val req = call.receive<DemandReplyRequest>()
            when (val request = prepareDemandReply.request(req.key, req.text)) {
                is PrepareDemandReply.Request.Accepted -> {
                    background.launch {
                        runCatching { request.run() }.onFailure { log.error("Préparation de la réponse à la demande ${req.key} en échec", it) }
                    }
                    call.respond(HttpStatusCode.Accepted, mapOf("status" to ApiMessages.STARTED))
                }
                PrepareDemandReply.Request.NotFound -> call.respond(HttpStatusCode.NotFound, mapOf("error" to ApiMessages.DEMAND_NOT_FOUND))
                PrepareDemandReply.Request.Closed -> call.respond(HttpStatusCode.Conflict, mapOf("error" to ApiMessages.DEMAND_CLOSED))
                PrepareDemandReply.Request.AlreadyRunning -> call.respond(HttpStatusCode.Conflict, mapOf("status" to ApiMessages.ALREADY_RUNNING))
            }
        }

        post("/demands/dismiss") {
            if (!discoveryState.dismissDemand(call.receive<DismissDemand>().key)) return@post call.respond(HttpStatusCode.NotFound, mapOf("error" to ApiMessages.DEMAND_NOT_FOUND))
            call.respond(HttpStatusCode.OK, mapOf("status" to ApiMessages.DEMAND_DISMISSED))
        }

        /** Blacklist an account: it leaves every list, its sequences stop, and discovery never brings it back. */
        post("/accounts/{id}/exclude") {
            val id = call.parameters["id"]!!.toLong()
            val reason = call.receiveOrDefault(ExcludeRequest("")).reason.ifBlank { ApiMessages.EXCLUDED_BY_HAND }
            accountRepo.excludeAccount(id, reason)
            eventRepo.logEvent(EventType.ACCOUNT_EXCLUDED, id)
            call.respond(HttpStatusCode.OK, mapOf("status" to ApiMessages.ACCOUNT_EXCLUDED))
        }

        post("/accounts/{id}/restore") {
            val id = call.parameters["id"]!!.toLong()
            accountRepo.restoreAccount(id)
            eventRepo.logEvent(EventType.ACCOUNT_RESTORED, id)
            call.respond(HttpStatusCode.OK, mapOf("status" to ApiMessages.ACCOUNT_RESTORED))
        }

        get("/blacklist") { call.respond(accountRepo.blacklist()) }

        /** Block a company by name, before or after discovery found it. */
        post("/blacklist") {
            val req = call.receive<BlockRequest>()
            require(CompanyNames.normalize(req.name).isNotEmpty()) { ApiMessages.NAME_REQUIRED }
            val accountId = accountRepo.blockName(req.name, req.reason?.trim()?.takeIf { it.isNotEmpty() })
            if (accountId != null) eventRepo.logEvent(EventType.ACCOUNT_EXCLUDED, accountId)
            call.respond(HttpStatusCode.Created, mapOf("status" to ApiMessages.NAME_BLOCKED))
        }

        post("/blacklist/{id}/remove") {
            accountRepo.unblockName(call.parameters["id"]!!.toLong())
            call.respond(HttpStatusCode.OK, mapOf("status" to ApiMessages.NAME_UNBLOCKED))
        }

        /**
         * The contact book: for each account worth writing to, the people already chosen, the legal officers
         * published by the company registry, and the searches to find the right role.
         */
        get("/book") { call.respond(contactBook()) }

        get("/book.csv") {
            call.response.headers.append("Content-Disposition", "attachment; filename=\"${ApiMessages.CSV_FILE_NAME}\"")
            call.respondText(bookCsv(contactBook()), ContentType.Text.CSV)
        }

        post("/import") { call.respond(importAccounts(call.receiveText())) }
    }
}
