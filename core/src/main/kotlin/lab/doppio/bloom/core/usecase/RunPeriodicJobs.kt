package lab.doppio.bloom.core.usecase

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.GdprPurgePayload
import lab.doppio.bloom.core.model.SendingPolicy
import lab.doppio.bloom.core.port.Coach
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.Discovery
import lab.doppio.bloom.core.port.DiscoveryStateRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.port.JobRunRepository
import lab.doppio.bloom.core.port.OfficerRepository
import lab.doppio.bloom.core.port.PageReadRepository
import org.slf4j.LoggerFactory

/** The periodic jobs. [key] is what the job_runs table stores, so it never changes. */
enum class JobName(val key: String) {
    DISCOVERY("discovery"),
    RESEARCH("research"),
    COACH("coach"),
    GDPR_PURGE("gdpr-purge"),
}

/**
 * Tâches périodiques, réservées en base pour leur période : un redémarrage ne les relance pas et ne les
 * oublie pas. Une tâche en échec ou interrompue est reprise une heure plus tard, dans la même période. Chacune tourne à part, une découverte longue ne fait plus sauter la recherche ni la purge.
 *  - découverte : chaque nuit entre 2h et 5h, suivie de la recherche ;
 *  - recherche (agent IA) : une fois par jour, à partir de 5h si la découverte ne l'a pas lancée ;
 *  - note du coach : une fois par semaine, à partir du lundi 7h ;
 *  - purge RGPD : une fois par mois, à partir du 1er à 4h.
 */
class RunPeriodicJobs(
    private val jobRunRepo: JobRunRepository,
    private val discovery: Discovery,
    private val runDiscovery: RunDiscovery,
    private val researchBatch: ResearchBatch,
    private val coach: Coach,
    private val eventRepo: EventRepository,
    private val contactRepo: ContactRepository,
    private val officerRepo: OfficerRepository,
    private val discoveryState: DiscoveryStateRepository,
    private val prepareDemandReplies: PrepareDemandReplies,
    private val replyRepo: ReplyRepository,
    private val factRepo: FactRepository,
    private val pageReadRepo: PageReadRepository,
    policy: SendingPolicy,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val zone = ZoneId.of(policy.timezone)

    /**
     * Claims the jobs due at [now] and hands each one to [spawn], so a long job does not hold up the caller.
     * The default runs them one after the other, in place.
     */
    suspend operator fun invoke(
        now: ZonedDateTime = ZonedDateTime.now(clock.withZone(zone)),
        spawn: suspend (suspend () -> Unit) -> Unit = { it() },
    ) {
        val today = now.toLocalDate()
        // Every tick: the Codeur feed only keeps the latest projects, a nightly read would miss most of them
        runCatching { discovery.pollDemands() }.onFailure {
            if (it is CancellationException) throw it
            log.warn("Lecture de Codeur en échec", it)
        }
        // Every tick as well, after the feed: replies of the new demands, a few at a time, without holding up the tick
        spawn {
            runCatching { prepareDemandReplies() }.onFailure {
                if (it is CancellationException) throw it
                log.warn("Préparation des réponses aux demandes en échec", it)
            }
        }

        // A manual run in progress would make the night job a no-op recorded as done: it is not claimed, the next tick retries
        if (now.hour in 2..4 && !runDiscovery.running) job(JobName.DISCOVERY, today, spawn) {
            runDiscovery()
            if (jobRunRepo.claimJob(JobName.RESEARCH.key, today)) run(JobName.RESEARCH) { researchBatch() }
        }
        if (now.hour >= 5) job(JobName.RESEARCH, today, spawn) { researchBatch() }

        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        if (today != monday || now.hour >= 7) job(JobName.COACH, monday, spawn) {
            val memo = coach.weeklyMemo()
            eventRepo.logEvent(EventType.WEEKLY_MEMO, payload = JsonPrimitive(memo).toString())
        }

        val firstOfMonth = today.withDayOfMonth(1)
        if (today != firstOfMonth || now.hour >= 4) job(JobName.GDPR_PURGE, firstOfMonth, spawn) {
            val purged = contactRepo.purgeStaleContacts()
            val officers = officerRepo.purgeStaleOfficers()
            val demands = discoveryState.purgeOldDemands()
            val replyBodies = replyRepo.purgeOldReplyBodies()
            // Not personal data, but nothing reads them any more
            val signals = factRepo.purgeOldSignals()
            val seenKeys = discoveryState.purgeOldSeen()
            val pageReads = pageReadRepo.purgeOldPageReads()
            eventRepo.logEvent(EventType.GDPR_PURGE, payload = GdprPurgePayload(purged, officers, demands, replyBodies, signals, seenKeys, pageReads).toJson())
        }
    }

    /** To call once, before the first pass: the jobs a restart cut short run again. */
    suspend fun reconcileInterrupted() {
        val interrupted = jobRunRepo.reconcileInterruptedJobs()
        if (interrupted > 0) log.warn("$interrupted tâche(s) périodique(s) interrompue(s) par un arrêt, reprises dans l'heure")
    }

    private suspend fun job(name: JobName, period: LocalDate, spawn: suspend (suspend () -> Unit) -> Unit, block: suspend () -> Unit) {
        if (!jobRunRepo.claimJob(name.key, period)) return
        spawn { run(name, block) }
    }

    private suspend fun run(name: JobName, block: suspend () -> Unit) {
        try {
            block()
            jobRunRepo.finishJob(name.key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("Tâche ${name.key} en échec", e)
            jobRunRepo.finishJob(name.key, e.message ?: e.javaClass.simpleName)
        }
    }
}
