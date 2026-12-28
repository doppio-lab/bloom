package lab.doppio.bloom.app.di

import lab.doppio.bloom.app.config.BloomConfig
import lab.doppio.bloom.app.outreach.MailConfig
import lab.doppio.bloom.app.outreach.Scheduler
import lab.doppio.bloom.core.port.AppSearch
import lab.doppio.bloom.core.port.CitedPages
import lab.doppio.bloom.core.port.DemandPages
import lab.doppio.bloom.core.port.WebSearch
import lab.doppio.bloom.core.usecase.AddContact
import lab.doppio.bloom.core.usecase.BookMeeting
import lab.doppio.bloom.core.usecase.CompleteContactEmail
import lab.doppio.bloom.core.usecase.CompleteTask
import lab.doppio.bloom.core.usecase.ContactBook
import lab.doppio.bloom.core.usecase.CreateAccount
import lab.doppio.bloom.core.usecase.DailyTokenBudget
import lab.doppio.bloom.core.usecase.DecideDraft
import lab.doppio.bloom.core.usecase.EnrollContact
import lab.doppio.bloom.core.usecase.GetBoard
import lab.doppio.bloom.core.usecase.GetOverview
import lab.doppio.bloom.core.usecase.GetResearchPause
import lab.doppio.bloom.core.usecase.ImportAccounts
import lab.doppio.bloom.core.usecase.ListDemands
import lab.doppio.bloom.core.usecase.ListToComplete
import lab.doppio.bloom.core.usecase.PlanDrafts
import lab.doppio.bloom.core.usecase.PrepareDemandReplies
import lab.doppio.bloom.core.usecase.PrepareDemandReply
import lab.doppio.bloom.core.usecase.ProcessReplies
import lab.doppio.bloom.core.usecase.ResearchBatch
import lab.doppio.bloom.core.usecase.ResearchDemand
import lab.doppio.bloom.core.usecase.ResearchOnce
import lab.doppio.bloom.core.usecase.ResearchQueue
import lab.doppio.bloom.core.usecase.ResolveFailedSend
import lab.doppio.bloom.core.usecase.ResumePausedSequences
import lab.doppio.bloom.core.usecase.OpposeContact
import lab.doppio.bloom.core.usecase.ReviewQueue
import lab.doppio.bloom.core.usecase.RunDiscovery
import lab.doppio.bloom.core.usecase.RunPeriodicJobs
import lab.doppio.bloom.core.usecase.SendNextApproved
import lab.doppio.bloom.core.usecase.SetContactLinkedin
import lab.doppio.bloom.core.usecase.StopContactSequences
import lab.doppio.bloom.core.usecase.SwitchSendingMode
import lab.doppio.bloom.core.usecase.UnsubscribeContact
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

/** What the application does. Free of Ktor and of the database, they only see ports. */
val useCasesModule: Module = module {
    singleOf(::CreateAccount)
    singleOf(::StopContactSequences)
    singleOf(::UnsubscribeContact)
    singleOf(::PlanDrafts)
    single { SendNextApproved(get(), get(), get(), get(), get(), get(), get(), get<MailConfig>().mailboxes, get(), get(), get<MailConfig>().dryRun) }
    single { SwitchSendingMode(get(), get(), get(), get(), get<MailConfig>().dryRun) }
    singleOf(::ResumePausedSequences)
    singleOf(::ProcessReplies)
    singleOf(::ResearchOnce)
    singleOf(::ResolveFailedSend)
    singleOf(::OpposeContact)
    // One instance for what refuses a run (RunTracker) and for what the page shows
    single { DailyTokenBudget(get(), limit = get<BloomConfig>().llm.dailyTokenBudget, clock = get()) }
    single { ResearchQueue(get(), get(), get(), staleAfterDays = get<BloomConfig>().research.staleDays) }
    single { ResearchBatch(get(), get(), batchSize = get<BloomConfig>().research.batchSize) }
    singleOf(::GetResearchPause)
    singleOf(::RunDiscovery)
    // What is looked up before a reply is written. Each source is optional: the web search needs a key
    single { ResearchDemand(get(), apps = getOrNull<AppSearch>(), web = getOrNull<WebSearch>(), pages = getOrNull<CitedPages>()) }
    // The page reader is not declared when page reading is turned off: the text is then pasted
    single { PrepareDemandReply(get(), get(), get(), pages = getOrNull<DemandPages>(), research = get()) }
    single { PrepareDemandReplies(get(), get(), get(), perTick = get<BloomConfig>().demandReplies.perTick) }
    singleOf(::ListDemands)
    singleOf(::RunPeriodicJobs)
    // A new enrollment wakes the planner. Resolved on use: the scheduler is declared in its own module.
    single { EnrollContact(get(), get(), get(), get(), get(), afterEnrolled = { get<Scheduler>().planSoon() }) }
    singleOf(::AddContact)
    singleOf(::DecideDraft)
    singleOf(::CompleteTask)
    singleOf(::ReviewQueue)
    single {
        val mail = get<MailConfig>()
        GetOverview(get(), get(), get(), get(), get(), get(), get(), get(), get(), mail.dryRun, mail.mailboxes.size, get())
    }
    singleOf(::ContactBook)
    singleOf(::ListToComplete)
    singleOf(::ImportAccounts)
    singleOf(::GetBoard)
    singleOf(::BookMeeting)
    singleOf(::CompleteContactEmail)
    singleOf(::SetContactLinkedin)
}
