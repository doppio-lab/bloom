package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.discovery.BoardRef
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Channel
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.DemandClosure
import lab.doppio.bloom.core.model.DemandFinding
import lab.doppio.bloom.core.model.DemandPage
import lab.doppio.bloom.core.model.DemandPageResult
import lab.doppio.bloom.core.model.DemandPageStatus
import lab.doppio.bloom.core.model.DemandReply
import lab.doppio.bloom.core.model.DemandReplyAttempt
import lab.doppio.bloom.core.model.DemandReplyDraft
import lab.doppio.bloom.core.model.DemandReplyOutcome
import lab.doppio.bloom.core.model.DiscoveryReport
import lab.doppio.bloom.core.model.Dossier
import lab.doppio.bloom.core.model.Draft
import lab.doppio.bloom.core.model.DraftStatus
import lab.doppio.bloom.core.model.Enrollment
import lab.doppio.bloom.core.model.EnrollmentStatus
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.InboundMail
import lab.doppio.bloom.core.model.Mailbox
import lab.doppio.bloom.core.model.Offer
import lab.doppio.bloom.core.model.PageRead
import lab.doppio.bloom.core.model.Persona
import lab.doppio.bloom.core.model.ReplyClassification
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.model.SendingMode
import lab.doppio.bloom.core.model.SendingModeState
import lab.doppio.bloom.core.model.Sequence
import lab.doppio.bloom.core.model.SequenceStep
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.model.Deal
import lab.doppio.bloom.core.model.latestPerTopic
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AgentRunRepository
import lab.doppio.bloom.core.port.AgentStats
import lab.doppio.bloom.core.port.DealRepository
import lab.doppio.bloom.core.port.InstanceLock
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.Blocked
import lab.doppio.bloom.core.port.Coach
import lab.doppio.bloom.core.port.AppFound
import lab.doppio.bloom.core.port.AppSearch
import lab.doppio.bloom.core.port.CitedPage
import lab.doppio.bloom.core.port.CitedPages
import lab.doppio.bloom.core.port.DemandPages
import lab.doppio.bloom.core.port.DemandResearchPlan
import lab.doppio.bloom.core.port.DemandResearchPlanner
import lab.doppio.bloom.core.port.WebResult
import lab.doppio.bloom.core.port.WebSearch
import lab.doppio.bloom.core.port.DemandReplyRepository
import lab.doppio.bloom.core.port.DemandReplyWriter
import lab.doppio.bloom.core.port.DemandRow
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.Discovery
import lab.doppio.bloom.core.port.DiscoveryStateRepository
import lab.doppio.bloom.core.port.PageReadRepository
import lab.doppio.bloom.core.port.DraftRepository
import lab.doppio.bloom.core.port.Drafter
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.Inbox
import lab.doppio.bloom.core.port.JobRunRepository
import lab.doppio.bloom.core.port.LastReply
import lab.doppio.bloom.core.port.MailSender
import lab.doppio.bloom.core.port.OfficerRepository
import lab.doppio.bloom.core.port.OfficerRow
import lab.doppio.bloom.core.port.ReplyClassifier
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.port.ReplyRow
import lab.doppio.bloom.core.port.Researcher
import lab.doppio.bloom.core.port.SendingModeRepository
import lab.doppio.bloom.core.port.SequenceRepository
import lab.doppio.bloom.core.port.SimulatedSendRepository
import lab.doppio.bloom.core.port.Transactions
import lab.doppio.bloom.core.scoring.ScoreBreakdown
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Wednesday 4 November 2026, 10:00 in Paris: inside the default sending window. */
val WEDNESDAY_MORNING: Instant = Instant.parse("2026-11-04T09:00:00Z")

fun clockAt(instant: Instant): Clock = Clock.fixed(instant, ZoneOffset.UTC)

/** A clock the test moves by hand. */
class MovingClock(var now: Instant) : Clock() {
    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}

val mailboxA = Mailbox("a@doppio.test", "pw", "A")
val mailboxB = Mailbox("b@doppio.test", "pw", "B")

class FakeSequenceRepository : SequenceRepository {
    val sequences = mutableListOf<Sequence>()
    val enrollments = mutableMapOf<Long, Enrollment>()
    val threads = mutableMapOf<Long, String>()
    private var nextId = 1L

    fun addEnrollment(contactId: ContactId, status: EnrollmentStatus = EnrollmentStatus.ACTIVE, sequenceId: Long = 1, nextStep: Int = 0): Enrollment {
        val e = Enrollment(nextId++, contactId, sequenceId, status, nextStep, null, "2026-11-01T09:00:00Z")
        enrollments[e.id] = e
        return e
    }

    fun status(id: Long) = enrollments.getValue(id).status

    override suspend fun ensureSequences(defaults: List<Sequence>) { sequences += defaults }
    override suspend fun all(): List<Sequence> = sequences
    override suspend fun sequenceFor(offer: Offer): Sequence? = sequences.firstOrNull { it.offer == offer }
    override suspend fun enroll(contactId: ContactId, sequenceId: Long): Long = addEnrollment(contactId, sequenceId = sequenceId).id
    override suspend fun enrollment(id: Long): Enrollment? = enrollments[id]
    override suspend fun activeEnrollments(): List<Enrollment> = enrollments.values.filter { it.status == EnrollmentStatus.ACTIVE }
    override suspend fun pausedEnrollments(): List<Enrollment> = enrollments.values.filter { it.status == EnrollmentStatus.PAUSED }
    override suspend fun enrolledContactIds(): Set<ContactId> = enrollments.values.filter { it.status != EnrollmentStatus.STOPPED_SIMULATION }.map { it.contactId }.toSet()
    override suspend fun enrollmentsOfContact(contactId: ContactId): List<Enrollment> = enrollments.values.filter { it.contactId == contactId }
    override suspend fun advance(enrollmentId: Long, nextStep: Int, threadMessageId: String?) {
        enrollments[enrollmentId] = enrollments.getValue(enrollmentId).copy(nextStep = nextStep)
    }
    override suspend fun threadMessageId(enrollmentId: Long): String? = threads[enrollmentId]
    override suspend fun setEnrollmentStatus(enrollmentId: Long, status: EnrollmentStatus) {
        enrollments[enrollmentId] = enrollments.getValue(enrollmentId).copy(status = status)
    }
}

class FakeContactRepository : ContactRepository {
    val contacts = mutableMapOf<ContactId, Contact>()
    val inbound = mutableListOf<ContactId>()
    private var nextId = 1L

    fun add(email: String? = "jane@client.test", accountId: AccountId = 10, name: String = "Jane Doe"): Contact {
        val c = Contact(nextId++, accountId, name, "CTO", Persona.CTO, email, null, "test")
        contacts[c.id] = c
        return c
    }

    override suspend fun addContact(c: Contact): ContactId { val id = nextId++; contacts[id] = c.copy(id = id); return id }
    override suspend fun contact(id: ContactId): Contact? = contacts[id]
    override suspend fun contactsOf(accountId: AccountId): List<Contact> = contacts.values.filter { it.accountId == accountId }
    override suspend fun contactsByAccount(): Map<AccountId, List<Contact>> = contacts.values.groupBy { it.accountId }
    override suspend fun contactByEmail(email: String): Contact? = contacts.values.firstOrNull { it.email.equals(email, ignoreCase = true) }
    override suspend fun updateContactEmail(contactId: ContactId, email: String, source: String) { contacts[contactId] = contacts.getValue(contactId).copy(email = email) }
    override suspend fun updateContactLinkedin(contactId: ContactId, url: String?) { contacts[contactId] = contacts.getValue(contactId).copy(linkedinUrl = url) }
    override suspend fun markInbound(contactId: ContactId) { inbound += contactId }
    override suspend fun purgeStaleContacts(now: Instant?): Int = 2
}

class FakeDraftRepository : DraftRepository {
    val drafts = mutableMapOf<Long, Draft>()
    val rejections = mutableMapOf<Pair<Long, Int>, Int>()
    val sentToday = mutableMapOf<String, Int>()
    val lastSent = mutableMapOf<String, Instant>()
    val messageIdToEnrollment = mutableMapOf<String, Long>()
    var claimWins = true
    var failureStatus = DraftStatus.APPROVED
    val claims = mutableListOf<Triple<Long, String, String>>()
    val sent = mutableListOf<Pair<Draft, String>>()
    val failures = mutableListOf<Pair<Long, String>>()
    private var nextId = 1L

    fun add(enrollmentId: Long, status: DraftStatus, step: Int = 0, channel: Channel = Channel.EMAIL, body: String = "Bonjour", createdAt: Instant? = null): Draft {
        val d = Draft(nextId++, enrollmentId, step, channel, "Sujet", body, emptyList(), null, "", status, createdAt = createdAt)
        drafts[d.id] = d
        return d
    }

    fun status(id: Long) = drafts.getValue(id).status

    override suspend fun hasOpenDraft(enrollmentId: Long, stepIndex: Int): Boolean =
        drafts.values.any { it.enrollmentId == enrollmentId && it.stepIndex == stepIndex && it.status in setOf(DraftStatus.PENDING_REVIEW, DraftStatus.APPROVED, DraftStatus.SENDING, DraftStatus.SIMULATED) }
    override suspend fun rejectedDrafts(enrollmentId: Long, stepIndex: Int): Int = rejections[enrollmentId to stepIndex] ?: 0
    override suspend fun createDraft(d: Draft): Long { val id = nextId++; drafts[id] = d.copy(id = id); return id }
    override suspend fun draft(id: Long): Draft? = drafts[id]
    override suspend fun draftsByStatus(status: DraftStatus, channel: Channel?): List<Draft> =
        drafts.values.filter { it.status == status && (channel == null || it.channel == channel) }
    override suspend fun decideDraft(id: Long, status: DraftStatus, editedSubject: String?, editedBody: String?, from: Set<DraftStatus>): Boolean {
        if (drafts.getValue(id).status !in from) return false
        drafts[id] = drafts.getValue(id).copy(status = status, subject = editedSubject ?: drafts.getValue(id).subject, body = editedBody ?: drafts.getValue(id).body)
        return true
    }
    override suspend fun humanEditedExamples(limit: Int): List<Draft> = emptyList()
    /** The due day of each draft, set by the planner. */
    val sendAfter = mutableMapOf<Long, Instant>()
    override suspend fun setSendAfter(id: Long, sendAfter: Instant) { this.sendAfter[id] = sendAfter }
    override suspend fun dueToSend(now: Instant?, limit: Int): List<Draft> =
        drafts.values.filter { it.status == DraftStatus.APPROVED && it.channel == Channel.EMAIL }.take(limit)
    /** Mailbox the previous email of an enrollment left from. */
    val mailboxes = mutableMapOf<Long, String>()
    override suspend fun mailboxOf(enrollmentId: Long): String? = mailboxes[enrollmentId]
    override suspend fun confirmSent(draft: Draft, now: Instant?): Boolean {
        if (drafts.getValue(draft.id).status != DraftStatus.FAILED) return false
        sent += draft to ""
        drafts[draft.id] = draft.copy(status = DraftStatus.SENT)
        return true
    }
    override suspend fun requeueFailed(id: Long): Boolean = decideDraft(id, DraftStatus.APPROVED, from = setOf(DraftStatus.FAILED))
    override suspend fun claimForSending(id: Long, messageId: String, mailbox: String): Boolean {
        if (!claimWins) return false
        claims += Triple(id, messageId, mailbox)
        drafts[id] = drafts.getValue(id).copy(status = DraftStatus.SENDING)
        return true
    }
    override suspend fun recordSent(draft: Draft, threadMessageId: String, now: Instant?) {
        sent += draft to threadMessageId
        drafts[draft.id] = draft.copy(status = DraftStatus.SENT)
    }
    override suspend fun recordSendFailure(id: Long, error: String, now: Instant?, maxAttempts: Int): DraftStatus {
        failures += id to error
        val status = if (maxAttempts <= 1) DraftStatus.FAILED else failureStatus
        drafts[id] = drafts.getValue(id).copy(status = status)
        return status
    }
    override suspend fun reconcileInterruptedSends(): Int = 0
    override suspend fun sentTodayBy(mailbox: String, since: Instant): Int = sentToday[mailbox] ?: 0
    override suspend fun lastSentAt(mailbox: String): Instant? = lastSent[mailbox]
    override suspend fun enrollmentByMessageId(messageId: String): Long? = messageIdToEnrollment[messageId]
}

/** Simulations over the same drafts and enrollments as the other fakes, as the real one works on the same tables. */
class FakeSimulatedSendRepository(private val drafts: FakeDraftRepository, private val sequences: FakeSequenceRepository) : SimulatedSendRepository {
    val simulatedToday = mutableMapOf<String, Int>()
    val lastSimulated = mutableMapOf<String, Instant>()

    /** Mailbox of the last simulated email of an enrollment. */
    val mailboxes = mutableMapOf<Long, String>()

    override suspend fun recordSimulated(draft: Draft, mailbox: String?, now: Instant?): Boolean {
        if (drafts.drafts.getValue(draft.id).status != DraftStatus.APPROVED) return false
        drafts.drafts[draft.id] = draft.copy(status = DraftStatus.SIMULATED)
        mailbox?.let { mailboxes[draft.enrollmentId] = it }
        sequences.advance(draft.enrollmentId, draft.stepIndex + 1)
        return true
    }
    override suspend fun isSimulated(enrollmentId: Long): Boolean = enrollmentId in simulatedEnrollmentIds()
    override suspend fun simulatedEnrollmentIds(): Set<Long> = drafts.drafts.values.filter { it.status == DraftStatus.SIMULATED }.map { it.enrollmentId }.toSet()
    override suspend fun closedContactIds(): Set<ContactId> =
        sequences.enrollments.values.filter { it.status == EnrollmentStatus.STOPPED_SIMULATION }.map { it.contactId }.toSet()
    override suspend fun simulatedTodayBy(mailbox: String, since: Instant): Int = simulatedToday[mailbox] ?: 0
    override suspend fun lastSimulatedAt(mailbox: String): Instant? = lastSimulated[mailbox]
    override suspend fun simulatedMailboxOf(enrollmentId: Long): String? = mailboxes[enrollmentId]
    override suspend fun closeSimulatedSequences(): Int {
        val closable = setOf(EnrollmentStatus.ACTIVE, EnrollmentStatus.PAUSED, EnrollmentStatus.COMPLETED)
        val ids = simulatedEnrollmentIds()
        drafts.drafts.values.filter { it.enrollmentId in ids && it.status in DraftRepository.UNDECIDED }
            .forEach { drafts.drafts[it.id] = it.copy(status = DraftStatus.REJECTED) }
        return ids.filter { sequences.status(it) in closable }.onEach { sequences.setEnrollmentStatus(it, EnrollmentStatus.STOPPED_SIMULATION) }.size
    }
    override suspend fun reopenApprovedEmails(): Int {
        val approved = drafts.drafts.values.filter { it.status == DraftStatus.APPROVED && it.channel == Channel.EMAIL }
        approved.forEach { drafts.drafts[it.id] = it.copy(status = DraftStatus.PENDING_REVIEW) }
        return approved.size
    }
}

class FakeSendingModeRepository(var state: SendingModeState = SendingModeState(SendingMode.TEST, null)) : SendingModeRepository {
    var failure: Exception? = null

    override suspend fun current(): SendingModeState { failure?.let { throw it }; return state }
    override suspend fun record(mode: SendingMode, since: Instant) { state = SendingModeState(mode, since) }
}

class FakeReplyRepository : ReplyRepository {
    val suppressed = mutableMapOf<String, String>()
    val saved = mutableListOf<ReplyIntent>()
    val recordedKeys = mutableSetOf<String>()

    override suspend fun saveReply(
        enrollmentId: Long?, from: String, subject: String?, body: String, intent: ReplyIntent,
        confidence: Double, followUpOn: LocalDate?, summary: String, receivedAt: Instant, inboundKey: String?,
    ): Long { saved += intent; last[from] = LastReply(intent, followUpOn, receivedAt); inboundKey?.let { recordedKeys += it }; return saved.size.toLong() }
    override suspend fun replyRecorded(inboundKey: String): Boolean = inboundKey in recordedKeys
    /** Last reply by sender address. */
    val last = mutableMapOf<String, LastReply>()
    override suspend fun lastReply(enrollmentId: Long, email: String?): LastReply? = last[email]
    /** Replies waiting for the user; a test adds rows here. */
    val open = mutableListOf<ReplyRow>()
    val handled = mutableListOf<Long>()

    override suspend fun openReplies(): List<ReplyRow> = open.filter { it.id !in handled }
    override suspend fun countOpenReplies(): Long = openReplies().size.toLong()
    override suspend fun markReplyHandled(id: Long) { handled += id }
    override suspend fun isSuppressed(email: String): Boolean = email in suppressed
    override suspend fun suppress(value: String, reason: String) { suppressed[value] = reason }
    override suspend fun purgeOldReplyBodies(now: Instant?): Int = 4
}

class FakeEventRepository : EventRepository {
    val events = mutableListOf<Pair<EventType, String>>()
    val types: List<EventType> get() = events.map { it.first }

    override suspend fun logEvent(type: EventType, accountId: AccountId?, contactId: ContactId?, draftId: Long?, payload: String) { events += type to payload }
    override suspend fun lastEvent(type: EventType): Pair<String, Instant>? = events.lastOrNull { it.first == type }?.let { it.second to WEDNESDAY_MORNING }
    override suspend fun countEvents(type: EventType, since: Instant): Int = types.count { it == type }
    override suspend fun eventTimes(types: Set<EventType>, since: Instant): List<Pair<EventType, Instant>> = emptyList()
    override suspend fun eventsSince(since: Instant): List<Triple<EventType, Long?, Instant>> = emptyList()
}

/** Keeps the page reads in memory. [failure] is thrown by every record, as a database that is down would. */
class FakePageReadRepository(private val failure: Exception? = null) : PageReadRepository {
    val reads = mutableListOf<Pair<AccountId, PageRead>>()

    override suspend fun record(accountId: AccountId, read: PageRead) {
        failure?.let { throw it }
        reads += accountId to read
    }
    override suspend fun purgeOldPageReads(now: Instant?): Int = 7
}

class FakeJobRunRepository : JobRunRepository {
    val claimed = mutableSetOf<Pair<String, LocalDate>>()
    val finished = mutableListOf<Pair<String, String?>>()

    override suspend fun claimJob(name: String, period: LocalDate, now: Instant?): Boolean = claimed.add(name to period)
    override suspend fun finishJob(name: String, error: String?, now: Instant?) { finished += name to error }
    var interrupted = 0
    var reconciled = 0
    override suspend fun reconcileInterruptedJobs(now: Instant?): Int { reconciled++; return interrupted }
}

class FakeFactRepository(var dossier: Dossier? = null) : FactRepository {
    var facts: List<Fact> = emptyList()
    var signals: List<Signal> = emptyList()
    override suspend fun saveFacts(facts: List<Fact>) {}
    override suspend fun factsOf(accountId: AccountId, maxAgeDays: Long): List<Fact> = facts.filter { it.accountId == accountId }
    override suspend fun factCounts(maxAgeDays: Long): Map<AccountId, Int> = facts.groupBy { it.accountId }.mapValues { it.value.latestPerTopic().size }
    override suspend fun saveSignals(signals: List<Signal>) {}
    override suspend fun signalsOf(accountId: AccountId, maxAgeDays: Long): List<Signal> = signals.filter { it.accountId == accountId }
    override suspend fun dominantSignal(accountId: AccountId): SignalType? = null
    override suspend fun saveDossier(d: Dossier) { dossier = d }
    override suspend fun dossier(accountId: AccountId): Dossier? = dossier
    override suspend fun purgeOldSignals(now: Instant?): Int = 5
}

class FakeAccountRepository(var rows: List<AccountRow> = emptyList()) : AccountRepository {
    override suspend fun upsertAccount(a: Account): AccountId = TODO()
    override suspend fun mergeDiscovered(a: Account): Pair<AccountId, Boolean> = TODO()
    /** Blacklisted accounts: still found by id, missing from every list, like the real repository. */
    val excluded = mutableListOf<Account>()
    override suspend fun account(id: AccountId): Account? = rows.firstOrNull { it.account.id == id }?.account ?: excluded.firstOrNull { it.id == id }
    override suspend fun accountsByScore(limit: Int): List<AccountRow> = rows.sortedByDescending { it.score }.take(limit)
    var toComplete: List<AccountRow> = emptyList()
    override suspend fun accountsToComplete(minScore: Int, limit: Int): List<AccountRow> = toComplete
    override suspend fun saveScore(s: ScoreBreakdown) {}
    override suspend fun excludeAccount(id: AccountId, reason: String) {
        excluded += rows.filter { it.account.id == id }.map { it.account }
        rows = rows.filter { it.account.id != id }
    }
    override suspend fun restoreAccount(id: AccountId) {}
    override suspend fun blockName(name: String, reason: String?): AccountId? = null
    override suspend fun unblockName(id: Long) {}
    override suspend fun blockedNames(): Set<String> = emptySet()
    override suspend fun blacklist(): List<Blocked> = emptyList()
}

class FakeOfficerRepository : OfficerRepository {
    override suspend fun saveOfficers(accountId: AccountId, officers: List<OfficerRow>) {}
    override suspend fun officersByAccount(): Map<AccountId, List<OfficerRow>> = emptyMap()
    override suspend fun accountsWithoutOfficers(limit: Int): List<Pair<AccountId, String>> = emptyList()
    override suspend fun purgeStaleOfficers(now: Instant?): Int = 1
}

class FakeDiscoveryStateRepository : DiscoveryStateRepository {
    override suspend fun wasSeen(key: String, withinDays: Long): Boolean = false
    override suspend fun markSeen(key: String, kept: Boolean, reason: String?) {}
    override suspend fun saveDemand(d: Demand): Boolean = true
    override suspend fun openDemands(limit: Int): List<Demand> = emptyList()
    override suspend fun dismissDemand(key: String): Boolean = true
    override suspend fun purgeOldDemands(now: Instant?): Int = 3
    override suspend fun purgeOldSeen(now: Instant?): Int = 6
    override suspend fun jobBoard(accountId: AccountId): Pair<BoardRef?, Instant>? = null
    override suspend fun saveJobBoard(accountId: AccountId, ref: BoardRef?) {}
}

class FakeMailSender : MailSender {
    data class Sent(val mailbox: Mailbox, val to: String, val subject: String, val body: String, val inReplyTo: String?, val messageId: String)

    val sent = mutableListOf<Sent>()
    var failure: Exception? = null
    private var counter = 0

    override fun newMessageId(mailbox: Mailbox): String = "<id${++counter}@${mailbox.address.substringAfter('@')}>"
    override suspend fun send(mailbox: Mailbox, to: String, subject: String, body: String, contactId: Long, language: String, inReplyTo: String?, messageId: String): String {
        failure?.let { throw it }
        sent += Sent(mailbox, to, subject, body, inReplyTo, messageId)
        return messageId
    }
}

class FakeInbox(var mails: List<InboundMail> = emptyList()) : Inbox {
    val seen = mutableMapOf<String, List<Long>>()
    val skipped = mutableMapOf<String, List<Long>>()
    override suspend fun skip(mailboxAddress: String, uids: List<Long>) { skipped[mailboxAddress] = skipped[mailboxAddress].orEmpty() + uids }

    override suspend fun poll(): List<InboundMail> = mails
    override suspend fun markSeen(mailboxAddress: String, uids: List<Long>) { seen[mailboxAddress] = (seen[mailboxAddress].orEmpty()) + uids }
}

fun inbound(uid: Long, from: String = "jane@client.test", body: String = "Merci", bounce: Boolean = false, inReplyTo: List<String> = emptyList()) =
    InboundMail("a@doppio.test", from, "Re: Sujet", body, inReplyTo, WEDNESDAY_MORNING, bounce, uid, "<m$uid@client.test>")

class FakeClassifier(var intent: ReplyIntent = ReplyIntent.NOT_INTERESTED, var failure: Exception? = null) : ReplyClassifier {
    /** Bodies the model was asked to read, failures included. */
    val calls = mutableListOf<String>()
    /** Bodies it never manages to read. */
    val unreadable = mutableSetOf<String>()

    override suspend fun classify(subject: String?, body: String, accountId: Long?): ReplyClassification {
        calls += body
        failure?.let { throw it }
        if (body in unreadable) throw IllegalStateException("unreadable answer")
        return ReplyClassification(intent, 0.9, null, null, "résumé", null)
    }
}

class FakeDrafter(var failure: Exception? = null) : Drafter {
    val calls = mutableListOf<Pair<Long, Int>>()

    override suspend fun draft(enrollment: Enrollment, sequence: Sequence, step: SequenceStep): Long {
        failure?.let { throw it }
        calls += enrollment.id to step.index
        return calls.size.toLong()
    }
}

class FakeResearcher : Researcher {
    val researched = mutableListOf<Long>()

    override suspend fun research(accountId: Long): ScoreBreakdown { researched += accountId; return ScoreBreakdown(accountId, 0, 0, 0, 0, null, emptyList()) }
}

class FakeCoach : Coach {
    override suspend fun weeklyMemo(): String = "note du lundi"
}

class FakeDiscovery : Discovery {
    var runs = 0
    var polls = 0

    override suspend fun run(): DiscoveryReport { runs++; return DiscoveryReport() }
    override suspend fun pollDemands(): Int { polls++; return 0 }
}

fun emailSequence(offer: Offer = Offer.DISCOVERY, id: Long = 1) = Sequence(id, "test", offer, listOf(SequenceStep(0, Channel.EMAIL, 0, "intent"), SequenceStep(1, Channel.EMAIL, 2, "relance")))

class FakeDealRepository : DealRepository {
    val deals = mutableListOf<Deal>()

    override suspend fun upsertDeal(d: Deal): Long {
        val id = if (d.id == 0L) deals.size + 1L else d.id
        deals.removeAll { it.id == id }
        deals += d.copy(id = id)
        return id
    }
    override suspend fun deals(): List<Deal> = deals
}

class FakeAgentRunRepository(var tokensToday: Long = 0) : AgentRunRepository {
    /** The start of the day, at each time the tokens were asked for. */
    val askedSince = mutableListOf<Instant>()

    override suspend fun logAgentRun(agent: String, accountId: AccountId?, model: String, inTok: Int, outTok: Int, durationMs: Long, success: Boolean, error: String?) {}
    override suspend fun tokensSince(since: Instant): Long = tokensToday.also { askedSince += since }
    override suspend fun agentStats(since: Instant): List<AgentStats> = emptyList()
}

/** [held]: this instance holds the lock now. [free]: the lock can be taken when it is not held. */
class FakeInstanceLock(var held: Boolean = true, var free: Boolean = true) : InstanceLock {
    override fun tryHold(): Boolean {
        if (!held && free) held = true
        return held
    }

    override fun isHeld(): Boolean = held
}

/** No database to roll back: the block just runs. A test that needs a rollback uses the real repositories. */
class FakeTransactions : Transactions {
    override suspend fun <T> atomically(block: suspend () -> T): T = block()
}

/** What a client could have written: long enough to be accepted as the text of a request. */
const val REQUEST_TEXT = "Nous cherchons un studio pour créer une application mobile de réservation pour notre réseau de salles de sport, sur iOS et Android."

class FakeDemandReplyRepository : DemandReplyRepository {
    val rows = linkedMapOf<String, DemandRow>()
    val dismissed = mutableSetOf<String>()

    fun add(key: String = "codeur:1", title: String = "Application mobile de réservation"): Demand {
        val d = Demand(key, "Codeur", title, "https://www.codeur.com/projects/${key.substringAfter(':')}-projet", "1 000 € à 10 000 €", listOf("Application mobile"), "2026-11-03T09:00:00Z")
        rows[key] = DemandRow(d)
        return d
    }

    fun row(key: String = "codeur:1"): DemandRow = rows.getValue(key)

    override suspend fun demandRows(limit: Int): List<DemandRow> = rows.values.filter { it.demand.key !in dismissed }.take(limit)
    override suspend fun demandRow(key: String): DemandRow? = rows[key]?.takeIf { key !in dismissed }
    override suspend fun saveReply(reply: DemandReply) {
        rows[reply.demandKey] = row(reply.demandKey).copy(reply = reply, attempt = DemandReplyAttempt())
    }
    override suspend fun recordAttempt(key: String, outcome: DemandReplyOutcome, error: String?, counts: Boolean, at: Instant) {
        val before = row(key).attempt
        rows[key] = row(key).copy(attempt = DemandReplyAttempt(before.attempts + if (counts) 1 else 0, at, outcome, error))
    }
    override suspend fun markPageRead(key: String, at: Instant) { rows[key] = row(key).copy(pageReadAt = at) }
    override suspend fun markClosed(key: String, closure: DemandClosure, at: Instant) { rows[key] = row(key).copy(closure = closure) }
}

class FakeDemandReplyWriter(var failure: Exception? = null) : DemandReplyWriter {
    val calls = mutableListOf<Pair<Demand, String>>()
    var draft = DemandReplyDraft("Un réseau de salles de sport veut une app de réservation.", "Commencer par la réservation hors ligne.", "Bonjour, une question ?")

    /** When set, the writer waits for it: lets a test observe a preparation in progress. */
    var gate: CompletableDeferred<Unit>? = null

    /** The findings handed over with each call. */
    val findings = mutableListOf<List<DemandFinding>>()

    override suspend fun write(demand: Demand, requestText: String, findings: List<DemandFinding>): DemandReplyDraft {
        calls += demand to requestText
        this.findings += findings
        gate?.await()
        failure?.let { throw it }
        return draft
    }
}

fun openPage(description: String = REQUEST_TEXT, status: DemandPageStatus = DemandPageStatus.OPEN) =
    DemandPageResult.Read(DemandPage("Application mobile de réservation", description, status, 12))

class FakeDemandPages(var result: DemandPageResult = openPage()) : DemandPages {
    val reads = mutableListOf<String>()
    var failure: Exception? = null

    override suspend fun read(demand: Demand): DemandPageResult {
        reads += demand.key
        failure?.let { throw it }
        return result
    }
}

class FakeDemandResearchPlanner(var plan: DemandResearchPlan = DemandResearchPlan(listOf("réservation cours sport"), listOf("Resamania API")), var failure: Exception? = null) : DemandResearchPlanner {
    var calls = 0

    override suspend fun plan(demand: Demand, requestText: String): DemandResearchPlan { calls++; failure?.let { throw it }; return plan }
}

class FakeAppSearch(var failure: Exception? = null) : AppSearch {
    val terms = mutableListOf<String>()
    var results = listOf(AppFound("Resa Sport", "Resa SAS", 4.6, 12345, "https://apps.apple.com/fr/app/id1", "Réservez vos cours de sport."))

    override suspend fun search(term: String, limit: Int): List<AppFound> { terms += term; failure?.let { throw it }; return results.take(limit) }
}

class FakeWebSearch(var failure: Exception? = null) : WebSearch {
    val queries = mutableListOf<String>()
    var results = listOf(WebResult("API Resamania", "https://www.resamania.com/api", "Une API REST pour le planning."))

    override suspend fun search(query: String, limit: Int): List<WebResult> { queries += query; failure?.let { throw it }; return results.take(limit) }
}

class FakeCitedPages(var page: CitedPage? = CitedPage("Notre salle", "Douze salles en Bretagne.")) : CitedPages {
    val urls = mutableListOf<String>()

    override suspend fun read(url: String, maxChars: Int): CitedPage? { urls += url; return page }
}
