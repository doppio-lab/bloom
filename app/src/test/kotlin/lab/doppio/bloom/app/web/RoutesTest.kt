package lab.doppio.bloom.app.web

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.head
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import lab.doppio.bloom.app.admin
import lab.doppio.bloom.app.routeTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.DealStage
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.ReplyRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoutesTest {
    @Test
    fun `health answers without credentials, for GET and HEAD`() = routeTest {
        assertEquals("ok", client.get("/health").bodyAsText())
        assertEquals(HttpStatusCode.OK, client.head("/health").status)
    }

    @Test
    fun `admin routes require basic auth`() = routeTest {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/overview").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/drafts").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/drafts") { header(HttpHeaders.Authorization, "Basic ZG9wcGlvOm5vcGU=") }.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/overview") { admin() }.status)
        assertEquals(HttpStatusCode.OK, client.get("/api/drafts") { admin() }.status)
    }

    @Test
    fun `a cross-site post is refused before it reaches the use case`() = routeTest { ports ->
        val enrollment = ports.sequences.addEnrollment(ports.contacts.add().id)
        val draft = ports.drafts.add(enrollment.id, DraftStatus.PENDING_REVIEW, step = 1, body = "Bonjour, une question ?")
        val response = client.post("/api/drafts/${draft.id}/reject") { admin(); header("Sec-Fetch-Site", "cross-site") }
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(draft.id))
        // The same request from the dashboard goes through
        assertEquals(HttpStatusCode.OK, client.post("/api/drafts/${draft.id}/reject") { admin(); header("Sec-Fetch-Site", "same-origin") }.status)
    }

    // --- Drafts -----------------------------------------------------------------------------

    private fun lab.doppio.bloom.app.TestPorts.pendingDraft(body: String = "Bonjour Jane, avez-vous regardé ma note ?"): Long {
        accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null))
        val enrollment = sequences.addEnrollment(contacts.add().id, nextStep = 1)
        return drafts.add(enrollment.id, DraftStatus.PENDING_REVIEW, step = 1, body = body).id
    }

    @Test
    fun `approving a draft answers 200 and stores the decision`() = routeTest { ports ->
        val id = ports.pendingDraft()
        val response = client.post("/api/drafts/$id/approve") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"status":"APPROVED"}""", response.bodyAsText())
        assertEquals(DraftStatus.APPROVED, ports.drafts.status(id))
    }

    @Test
    fun `approving without a body works too`() = routeTest { ports ->
        val id = ports.pendingDraft()
        assertEquals(HttpStatusCode.OK, client.post("/api/drafts/$id/approve") { admin() }.status)
    }

    @Test
    fun `rejecting a draft answers 200`() = routeTest { ports ->
        val id = ports.pendingDraft()
        val response = client.post("/api/drafts/$id/reject") { admin() }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"status":"REJECTED"}""", response.bodyAsText())
        assertEquals(DraftStatus.REJECTED, ports.drafts.status(id))
    }

    @Test
    fun `deciding a draft that is already decided answers 409 and changes nothing`() = routeTest { ports ->
        val id = ports.pendingDraft()
        assertEquals(HttpStatusCode.OK, client.post("/api/drafts/$id/reject") { admin() }.status)
        val approve = client.post("/api/drafts/$id/approve") { admin() }
        val reject = client.post("/api/drafts/$id/reject") { admin() }
        assertEquals(HttpStatusCode.Conflict, approve.status)
        assertEquals(HttpStatusCode.Conflict, reject.status)
        assertTrue("n'est plus à valider" in approve.bodyAsText())
        assertEquals(DraftStatus.REJECTED, ports.drafts.status(id))
    }

    @Test
    fun `an unknown draft answers 404`() = routeTest {
        assertEquals(HttpStatusCode.NotFound, client.post("/api/drafts/999/approve") { admin() }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/drafts/999/reject") { admin() }.status)
    }

    @Test
    fun `approval applies the guard again, so a blocked draft cannot be approved`() = routeTest { ports ->
        val blocked = ports.pendingDraft(body = "Notre synergie vous plairait, non ?")
        val response = client.post("/api/drafts/$blocked/approve") { admin() }
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertTrue("synergie" in response.bodyAsText())
        assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(blocked))

        // A human correction goes through the guard too
        val ok = ports.pendingDraft()
        val edited = client.post("/api/drafts/$ok/approve") {
            admin(); contentType(ContentType.Application.Json); setBody("""{"body":"Une synergie, vous en pensez quoi ?"}""")
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, edited.status)
        assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(ok))
    }

    // --- Unsubscribe --------------------------------------------------------------------------

    /** A contact with one sequence in each status. Returns the contact and the unsubscribe token. */
    private fun lab.doppio.bloom.app.TestPorts.contactWithSequences(): Pair<Long, String> {
        val contact = contacts.add(email = "jane@client.test")
        EnrollmentStatus.entries.forEach { sequences.addEnrollment(contact.id, it) }
        return contact.id to tokens.tokenFor(contact.id)
    }

    @Test
    fun `the unsubscribe link suppresses the address and stops only running sequences`() = routeTest { ports ->
        val (contactId, token) = ports.contactWithSequences()
        val response = client.get("/u/$token")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue("C'est fait." in response.bodyAsText())
        assertTrue("jane@client.test" in ports.replies.suppressed)
        // ACTIVE and PAUSED became STOPPED_UNSUBSCRIBE (that status was also seeded once), history is kept as it was
        val statuses = ports.sequences.enrollments.values.filter { it.contactId == contactId }.map { it.status }
        assertEquals(3, statuses.count { it == EnrollmentStatus.STOPPED_UNSUBSCRIBE })
        EnrollmentStatus.entries.filterNot { it in setOf(EnrollmentStatus.ACTIVE, EnrollmentStatus.PAUSED, EnrollmentStatus.STOPPED_UNSUBSCRIBE) }
            .forEach { assertEquals(1, statuses.count { s -> s == it }, it.name) }
        assertTrue(ports.events.types.contains(EventType.UNSUBSCRIBED))
    }

    @Test
    fun `the one-click POST of RFC 8058 does the same`() = routeTest { ports ->
        val (contactId, token) = ports.contactWithSequences()
        val response = client.post("/u/$token") { contentType(ContentType.Application.FormUrlEncoded); setBody("List-Unsubscribe=One-Click") }
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue("jane@client.test" in ports.replies.suppressed)
        assertEquals(3, ports.sequences.enrollments.values.count { it.contactId == contactId && it.status == EnrollmentStatus.STOPPED_UNSUBSCRIBE })
        assertEquals(1, ports.sequences.enrollments.values.count { it.contactId == contactId && it.status == EnrollmentStatus.COMPLETED })
    }

    @Test
    fun `an invalid token answers 400 and changes nothing`() = routeTest { ports ->
        val (contactId, token) = ports.contactWithSequences()
        val get = client.get("/u/$contactId.deadbeef")
        assertEquals(HttpStatusCode.BadRequest, get.status)
        assertEquals("Lien invalide.", get.bodyAsText())
        assertEquals(HttpStatusCode.BadRequest, client.post("/u/not-a-token").status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/u/${token}x").status)
        assertTrue(ports.replies.suppressed.isEmpty())
        assertEquals(1, ports.sequences.enrollments.values.count { it.status == EnrollmentStatus.STOPPED_UNSUBSCRIBE })
    }

    // --- Contacts -----------------------------------------------------------------------------

    @Test
    fun `the enroll endpoint starts a sequence, then refuses while it runs`() = routeTest { ports ->
        val contact = ports.contacts.add()
        val first = client.post("/api/contacts/${contact.id}/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.Created, first.status)
        assertTrue("enrollmentId" in first.bodyAsText())
        val second = client.post("/api/contacts/${contact.id}/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.BadRequest, second.status)
        assertTrue("déjà inscrit" in second.bodyAsText())
        assertEquals(1, ports.sequences.enrollments.size)
    }

    @Test
    fun `a human can enroll again once the previous sequence is over`() = routeTest { ports ->
        val contact = ports.contacts.add()
        ports.sequences.addEnrollment(contact.id, EnrollmentStatus.COMPLETED)
        val response = client.post("/api/contacts/${contact.id}/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(2, ports.sequences.enrollments.size)
    }

    @Test
    fun `the enroll endpoint refuses a contact who opted out, and an unknown contact`() = routeTest { ports ->
        val contact = ports.contacts.add()
        ports.replies.suppressed[contact.email!!] = "opposition"
        val refused = client.post("/api/contacts/${contact.id}/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertTrue(ports.sequences.enrollments.isEmpty())
        assertEquals(HttpStatusCode.NotFound, client.post("/api/contacts/999/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }.status)
    }

    @Test
    fun `adding a contact with an email to an account starts its sequence`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null))
        val response = client.post("/api/accounts/10/contacts") {
            admin(); contentType(ContentType.Application.Json)
            setBody("""{"fullName":"Jane Doe","role":"CTO","email":"jane@acme.test"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status)
        assertTrue("Séquence lancée" in response.bodyAsText())
        assertEquals(1, ports.sequences.enrollments.size)
    }

    @Test
    fun `without an email nor a Dropcontact key the contact is only saved`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null))
        val response = client.post("/api/accounts/10/contacts") {
            admin(); contentType(ContentType.Application.Json); setBody("""{"fullName":"Jane Doe","role":"CTO"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status)
        assertTrue("Ajoutez son email" in response.bodyAsText())
        assertTrue(ports.sequences.enrollments.isEmpty())
    }

    // --- Parcours ------------------------------------------------------------------------------

    @Test
    fun `the board lists a prospect to complete with the action expected from the user`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null))
        ports.accounts.toComplete = ports.accounts.rows
        val body = client.get("/api/board") { admin() }.bodyAsText()
        assertTrue("TO_START" in body, body)
        assertTrue("FIND_CONTACT" in body, body)
    }

    @Test
    fun `the board gives the parts of a score with readable reasons`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 26, 34, 0, null, listOf("+20 signal quality_complaints"), "2026-10-10T00:14:00Z"))
        ports.accounts.toComplete = ports.accounts.rows
        val body = client.get("/api/board") { admin() }.bodyAsText()
        assertTrue(""""fit":26,"intent":34,"warm":0,"refreshedAt":"2026-10-10T00:14:00Z","reasons":[{"part":"SIGNALS","text":"+20 plaintes qualité (avis)"}]""" in body, body)
    }

    @Test
    fun `the API tells simulations from real sends`() = routeTest { ports ->
        val old = ports.pendingDraft()
        ports.drafts.drafts[old] = ports.drafts.drafts.getValue(old).copy(createdAt = java.time.Instant.parse("2026-11-03T09:00:00Z"))
        val sequence = ports.drafts.drafts.getValue(old).enrollmentId
        ports.drafts.add(sequence, DraftStatus.SIMULATED)
        val note = ports.drafts.add(sequence, DraftStatus.APPROVED, step = 1, channel = lab.doppio.bloom.core.model.Channel.LINKEDIN)
        ports.events.logEvent(EventType.EMAIL_SIMULATED)
        ports.modes.state = lab.doppio.bloom.core.model.SendingModeState(lab.doppio.bloom.core.model.SendingMode.REAL, java.time.Instant.parse("2026-11-04T08:00:00Z"))

        val overview = client.get("/api/overview") { admin() }.bodyAsText()
        assertTrue(""""simulated":1""" in overview, overview)
        assertTrue(""""modeSince":"2026-11-04T08:00:00Z"""" in overview, overview)
        assertTrue(""""sent":0""" in overview, overview)
        val board = client.get("/api/board") { admin() }.bodyAsText()
        assertTrue(""""simulated":true""" in board, board)
        val drafts = client.get("/api/drafts") { admin() }.bodyAsText()
        assertTrue(""""fromTestMode":true""" in drafts, drafts)
        assertTrue("createdAt" !in drafts, "the date stays inside: $drafts")
        assertTrue("SIMULATED" in client.get("/api/drafts?status=SIMULATED") { admin() }.bodyAsText())
        assertEquals("""{"status":"SIMULATED"}""", client.post("/api/drafts/${note.id}/done") { admin() }.bodyAsText())
    }

    @Test
    fun `recording a meeting creates the deal and closes the reply`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme"), 60, 0, 0, 0, null, emptyList(), null))
        ports.replies.open += ReplyRow(7, null, "jane@acme.test", ReplyIntent.MEETING_REQUEST, "appel jeudi", null, "2026-11-04T09:00:00Z", false)
        val response = client.post("/api/accounts/10/meeting") { admin(); contentType(ContentType.Application.Json); setBody("""{"replyId":7}""") }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(DealStage.MEETING), ports.deals.deals.map { it.stage })
        assertEquals(listOf(7L), ports.replies.handled)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/accounts/99/meeting") { admin(); contentType(ContentType.Application.Json); setBody("{}") }.status)
    }

    @Test
    fun `adding the missing email starts the sequence, a bad address answers 400`() = routeTest { ports ->
        val contact = ports.contacts.add(email = null)
        val bad = client.post("/api/contacts/${contact.id}/email") { admin(); contentType(ContentType.Application.Json); setBody("""{"email":"jane"}""") }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        val ok = client.post("/api/contacts/${contact.id}/email") { admin(); contentType(ContentType.Application.Json); setBody("""{"email":"jane@acme.test"}""") }
        assertEquals(HttpStatusCode.OK, ok.status)
        assertTrue("séquence lancée" in ok.bodyAsText())
        assertEquals(1, ports.sequences.enrollments.size)
    }

    @Test
    fun `le profil LinkedIn d'un contact s'enregistre, se retire et refuse une autre adresse`() = routeTest { ports ->
        val contact = ports.contacts.add()
        suspend fun set(id: Long, url: String) = client.post("/api/contacts/$id/linkedin") { admin(); contentType(ContentType.Application.Json); setBody("""{"url":"$url"}""") }

        val saved = set(contact.id, "https://www.linkedin.com/in/jane")
        assertEquals(HttpStatusCode.OK, saved.status)
        assertEquals("""{"message":"Profil LinkedIn enregistré"}""", saved.bodyAsText())
        assertEquals("https://www.linkedin.com/in/jane", ports.contacts.contact(contact.id)?.linkedinUrl)

        val bad = set(contact.id, "https://evil.test/linkedin.com/in/jane")
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertEquals("""{"error":"Le profil LinkedIn doit être une adresse https sur linkedin.com"}""", bad.bodyAsText())

        assertEquals("""{"message":"Profil LinkedIn retiré"}""", set(contact.id, "").bodyAsText())
        assertEquals(null, ports.contacts.contact(contact.id)?.linkedinUrl)
        assertEquals(HttpStatusCode.NotFound, set(99, "https://www.linkedin.com/in/jane").status)
    }

    @Test
    fun `une carte de Parcours donne le site, le profil, la source et les faits`() = routeTest { ports ->
        ports.accounts.rows = listOf(AccountRow(Account(10, "Acme", domain = "acme.test"), 60, 0, 0, 0, null, emptyList(), null))
        ports.contacts.add()
        val body = client.get("/api/board") { admin() }.bodyAsText()
        for (field in listOf(""""domain":"acme.test"""", """"contactSource":"test"""", """"contactLinkedinSearchUrl":"https://www.linkedin.com/search/""")) assertTrue(field in body, "$field in $body")
        assertTrue(""""factCount":0""" in body, body)
        assertTrue(""""contactLinkedinUrl":null""" in body, body)
    }

    @Test
    fun `adding the email of a person who opposed prospecting answers 400 with an error and starts nothing`() = routeTest { ports ->
        val contact = ports.contacts.add(email = null)
        ports.replies.suppressed["jane@acme.test"] = "opposition"
        val response = client.post("/api/contacts/${contact.id}/email") { admin(); contentType(ContentType.Application.Json); setBody("""{"email":"jane@acme.test"}""") }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue("\"error\"" in response.bodyAsText(), response.bodyAsText())
        assertTrue(ports.sequences.enrollments.isEmpty())
    }

    // --- Demandes ------------------------------------------------------------------------------

    private val json = ContentType.Application.Json

    private suspend fun waitFor(what: String, condition: () -> Boolean) = kotlinx.coroutines.withTimeout(5_000) {
        while (!condition()) kotlinx.coroutines.delay(10)
    }.let { check(condition()) { what } }

    @Test
    fun `la liste des demandes donne chaque demande avec sa réponse et son état`() = routeTest { ports ->
        ports.demands.add("codeur:1")
        ports.demands.add("codeur:2", title = "Autre demande")
        ports.demands.saveReply(
            lab.doppio.bloom.core.model.DemandReply(
                "codeur:1", "Un réseau de salles veut une app.", "Commencer hors ligne.", "Bonjour, une question ?", listOf("À relire"),
                "playguide", listOf("[WARN] exclamation : ton trop vendeur"), lab.doppio.bloom.core.model.DemandReplyBasis.PASTED, "2026-11-04T09:00:00Z",
                listOf(lab.doppio.bloom.core.model.DemandFinding(lab.doppio.bloom.core.model.DemandFindingKind.APP, "« Resa Sport » : pas encore noté", "https://apps.apple.com/fr/app/id1", excerpt = "jamais renvoyé")),
            ),
        )
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/demands").status)
        assertEquals(
            """[{"demand":{"key":"codeur:1","source":"Codeur","title":"Application mobile de réservation","url":"https://www.codeur.com/projects/1-projet",""" +
                """"budget":"1 000 € à 10 000 €","categories":["Application mobile"],"publishedAt":"2026-11-03T09:00:00Z"},"state":"READY","running":false,"canReadPage":false,""" +
                """"reply":{"demandKey":"codeur:1","understanding":"Un réseau de salles veut une app.","angle":"Commencer hors ligne.","body":"Bonjour, une question ?",""" +
                """"cautions":["À relire"],"referenceKey":"playguide","guardReport":["[WARN] exclamation : ton trop vendeur"],"basis":"PASTED","createdAt":"2026-11-04T09:00:00Z",""" +
                """"research":[{"kind":"APP","summary":"« Resa Sport » : pas encore noté","url":"https://apps.apple.com/fr/app/id1"}]},""" +
                """"referenceClient":"PlayGuide","error":null,"closedAs":null},""" +
                """{"demand":{"key":"codeur:2","source":"Codeur","title":"Autre demande","url":"https://www.codeur.com/projects/2-projet",""" +
                """"budget":"1 000 € à 10 000 €","categories":["Application mobile"],"publishedAt":"2026-11-03T09:00:00Z"},"state":"NEEDS_TEXT","running":false,"canReadPage":false,"reply":null,"referenceClient":null,"error":null,"closedAs":null}]""",
            client.get("/api/demands") { admin() }.bodyAsText(),
        )
    }

    @Test
    fun `préparer une réponse à partir d'un texte collé répond 202 et confie le texte au rédacteur`() = routeTest { ports ->
        ports.demands.add()
        val text = lab.doppio.bloom.core.usecase.REQUEST_TEXT
        val response = client.post("/api/demands/reply") { admin(); contentType(json); setBody("""{"key":"codeur:1","text":"$text"}""") }
        assertEquals(HttpStatusCode.Accepted, response.status)
        assertEquals("""{"status":"lancée"}""", response.bodyAsText())
        waitFor("the reply is stored") { ports.demands.row().reply != null }
        assertEquals(text, ports.replyWriter.calls.single().second)
        assertTrue(""""state":"READY"""" in client.get("/api/demands") { admin() }.bodyAsText())
    }

    @Test
    fun `préparer sans texte et sans lecture de page répond 400`() = routeTest { ports ->
        ports.demands.add()
        val missing = client.post("/api/demands/reply") { admin(); contentType(json); setBody("""{"key":"codeur:1"}""") }
        assertEquals(HttpStatusCode.BadRequest, missing.status)
        assertEquals("""{"error":"Collez le texte de la demande pour préparer la réponse"}""", missing.bodyAsText())
        val short = client.post("/api/demands/reply") { admin(); contentType(json); setBody("""{"key":"codeur:1","text":"Trop court."}""") }
        assertEquals(HttpStatusCode.BadRequest, short.status)
        assertEquals("""{"error":"Le texte collé est trop court pour préparer une réponse"}""", short.bodyAsText())
        assertTrue(ports.replyWriter.calls.isEmpty())
    }

    @Test
    fun `une demande inconnue répond 404, une demande fermée 409`() = routeTest { ports ->
        val body = """{"key":"codeur:1","text":"${lab.doppio.bloom.core.usecase.REQUEST_TEXT}"}"""
        val unknown = client.post("/api/demands/reply") { admin(); contentType(json); setBody(body) }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("""{"error":"Demande introuvable"}""", unknown.bodyAsText())

        ports.demands.add()
        ports.demands.markClosed("codeur:1", lab.doppio.bloom.core.model.DemandClosure.CLOSED, java.time.Instant.EPOCH)
        val closed = client.post("/api/demands/reply") { admin(); contentType(json); setBody(body) }
        assertEquals(HttpStatusCode.Conflict, closed.status)
        assertEquals("""{"error":"Cette demande est fermée sur Codeur"}""", closed.bodyAsText())
        assertTrue(""""state":"CLOSED","running":false,"canReadPage":false,"reply":null,"referenceClient":null,"error":null,"closedAs":"CLOSED"""" in client.get("/api/demands") { admin() }.bodyAsText())
    }

    @Test
    fun `une préparation déjà en cours répond 409`() = routeTest { ports ->
        ports.demands.add()
        ports.replyWriter.gate = kotlinx.coroutines.CompletableDeferred()
        val body = """{"key":"codeur:1","text":"${lab.doppio.bloom.core.usecase.REQUEST_TEXT}"}"""
        assertEquals(HttpStatusCode.Accepted, client.post("/api/demands/reply") { admin(); contentType(json); setBody(body) }.status)
        val second = client.post("/api/demands/reply") { admin(); contentType(json); setBody(body) }
        assertEquals(HttpStatusCode.Conflict, second.status)
        assertEquals("""{"status":"déjà en cours"}""", second.bodyAsText())
        assertTrue(""""running":true""" in client.get("/api/demands") { admin() }.bodyAsText())
        ports.replyWriter.gate!!.complete(Unit)
        waitFor("the reply is stored") { ports.demands.row().reply != null }
    }

    @Test
    fun `un JSON illisible répond 400, pas 500`() = routeTest { ports ->
        val contact = ports.contacts.add(email = null)
        val response = client.post("/api/contacts/${contact.id}/email") { admin(); contentType(ContentType.Application.Json); setBody("{") }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `une correction illisible n'approuve pas le texte d'origine`() = routeTest { ports ->
        val contact = ports.contacts.add()
        val draft = ports.drafts.add(ports.sequences.addEnrollment(contact.id).id, DraftStatus.PENDING_REVIEW)
        val response = client.post("/api/drafts/${draft.id}/approve") { admin(); contentType(ContentType.Application.Json); setBody("{\"body\":") }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(draft.id))
    }

    @Test
    fun `chaque réponse interdit les cadres et les ressources d'un autre hôte`() = routeTest {
        val page = client.get("/") { admin() }
        assertEquals(HttpStatusCode.OK, page.status)
        val policy = page.headers["Content-Security-Policy"].orEmpty()
        assertTrue("default-src 'self'" in policy && "frame-ancestors 'none'" in policy, policy)
        assertEquals("nosniff", page.headers["X-Content-Type-Options"])
        assertEquals(HttpStatusCode.OK, client.get("/prisme/tokens.css") { admin() }.status)
    }

    @Test
    fun `le tableau de bord est compressé quand le navigateur l'accepte`() = routeTest {
        val page = client.get("/") { admin(); header(HttpHeaders.AcceptEncoding, "gzip") }
        assertEquals("gzip", page.headers[HttpHeaders.ContentEncoding])
    }

    @Test
    fun `une cellule du carnet n'est jamais lue comme une formule`() {
        assertEquals("\"'=HYPERLINK(1)\"", csvCell("=HYPERLINK(1)"))
        assertEquals("\"Jane \"\"JD\"\" Doe\"", csvCell("Jane \"JD\" Doe"))
    }

    @Test
    fun `health says which part is down, without credentials`() = routeTest { ports ->
        ports.databaseUp = false
        val down = client.get("/health")
        assertEquals(HttpStatusCode.ServiceUnavailable, down.status)
        assertEquals("database", down.bodyAsText())
        assertEquals(HttpStatusCode.ServiceUnavailable, client.head("/health").status)
    }

    @Test
    fun `un envoi en échec se règle depuis le tableau de bord, une seule fois`() = routeTest { ports ->
        val enrollment = ports.sequences.addEnrollment(ports.contacts.add().id)
        val failed = ports.drafts.add(enrollment.id, DraftStatus.FAILED)
        suspend fun resolve(outcome: String) = client.post("/api/drafts/${failed.id}/failed") { admin(); contentType(ContentType.Application.Json); setBody("""{"outcome":"$outcome"}""") }
        assertEquals(HttpStatusCode.BadRequest, resolve("AUTRE").status)
        assertEquals(HttpStatusCode.OK, resolve("RETRY").status)
        assertEquals(DraftStatus.APPROVED, ports.drafts.status(failed.id))
        val again = resolve("SENT")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals("""{"error":"cet envoi n'est plus en échec"}""", again.bodyAsText())
    }

    @Test
    fun `une opposition notée à la main arrête la séquence et interdit de la relancer`() = routeTest { ports ->
        val contact = ports.contacts.add(email = "jane@client.test")
        ports.sequences.addEnrollment(contact.id)
        assertEquals(HttpStatusCode.OK, client.post("/api/contacts/${contact.id}/oppose") { admin() }.status)
        assertTrue("jane@client.test" in ports.replies.suppressed)
        val again = client.post("/api/contacts/${contact.id}/enroll") { admin(); contentType(ContentType.Application.Json); setBody("{}") }
        assertTrue("opposé" in again.bodyAsText())
        val noEmail = client.post("/api/contacts/${ports.contacts.add(email = null).id}/oppose") { admin() }
        assertEquals(HttpStatusCode.BadRequest, noEmail.status)
    }

    @Test
    fun `an unreadable decision body is a 400, never the original draft approved`() = routeTest { ports ->
        val id = ports.pendingDraft()
        val response = client.post("/api/drafts/$id/approve") { admin(); contentType(ContentType.Application.Json); setBody("{\"subject\": ") }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(DraftStatus.PENDING_REVIEW, ports.drafts.status(id))
    }

    @Test
    fun `a contact whose email is a list is refused with a 400 before anything is written`() = routeTest { ports ->
        val body = """{"accountId":10,"fullName":"Jane Doe","role":"CTO","persona":"CTO","email":"a@x.fr, b@y.fr","dataSource":"test"}"""
        val response = client.post("/api/contacts") { admin(); contentType(ContentType.Application.Json); setBody(body) }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("""{"error":"Adresse email invalide : « a@x.fr, b@y.fr »"}""", response.bodyAsText())
        assertTrue(ports.contacts.contacts.isEmpty())
    }

    @Test
    fun `an account whose contact has an invalid email is refused before the account is created`() = routeTest {
        // upsertAccount is not implemented by the fake: reaching it would answer 500, not 400
        val body = """{"account":{"name":"Acme"},"contacts":[{"accountId":0,"fullName":"Jane","role":"CTO","persona":"CTO","email":"nope","dataSource":"test"}],"researchNow":false}"""
        val response = client.post("/api/accounts") { admin(); contentType(ContentType.Application.Json); setBody(body) }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `a manual discovery is refused on an instance that does not run the loops`() = routeTest { ports ->
        client.get("/health") // the application starts with the first call
        ports.instanceLock.held = false
        ports.instanceLock.free = false
        ports.leader.ensureLeader()
        val response = client.post("/api/discovery/run") { admin() }
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("""{"error":"cette instance ne tient pas les tâches de fond, réessayer dans une minute"}""", response.bodyAsText())
    }
}
