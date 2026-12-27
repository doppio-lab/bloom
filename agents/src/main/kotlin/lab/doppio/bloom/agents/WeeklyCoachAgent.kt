package lab.doppio.bloom.agents

import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.AgentRunRepository
import lab.doppio.bloom.core.port.Coach
import lab.doppio.bloom.core.port.DealRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import java.time.Clock
import java.time.LocalDate

class WeeklyCoachAgent(
    private val llm: Llm,
    private val eventRepo: EventRepository,
    private val accountRepo: AccountRepository,
    private val dealRepo: DealRepository,
    private val factRepo: FactRepository,
    private val agentRunRepo: AgentRunRepository,
    private val tracker: RunTracker,
    private val clock: Clock = Clock.systemDefaultZone(),
) : Coach {
    override suspend fun weeklyMemo(): String {
        val metrics = MetricsTools(eventRepo, accountRepo, dealRepo, factRepo, agentRunRepo, clock)
        return tracker.track(AgentName.WEEKLY_COACH, null, llm.writer) {
            ToolLoop(llm, llm.writer, metrics.specs, CoachLimits.MAX_MODEL_CALLS).run(Prompts.coach, Prompts.coachTask(LocalDate.now(clock)))
        }
    }
}
