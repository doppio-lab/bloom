package lab.doppio.bloom.data.persistence

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.model.latestPerTopic
import lab.doppio.bloom.data.TestDatabase
import lab.doppio.bloom.data.persistence.account.ExposedAccountRepository
import lab.doppio.bloom.data.persistence.fact.ExposedFactRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FactRepositoryTest {
    private val now = Instant.parse("2026-11-10T08:00:00Z")
    private val facts = ExposedFactRepository(Clock.fixed(now, ZoneOffset.UTC))
    private val accounts = ExposedAccountRepository()

    @BeforeTest
    fun clean() = TestDatabase.reset()

    private fun fact(id: String, at: String) = Fact(id, 1, FactKind.COMPANY_REGISTRY, "Acme : code NAF 62.01Z", "https://registry/acme", at)

    @Test
    fun `reading a known fact again refreshes its date so it does not age out`() = runTest {
        val account = accounts.upsertAccount(Account(name = "Acme"))
        facts.saveFacts(listOf(fact("f1", "2026-05-01T00:00:00Z").copy(accountId = account)))
        // 193 days old: outside the 120 day window
        assertEquals(0, facts.factsOf(account).size)

        facts.saveFacts(listOf(fact("f1", "2026-11-09T00:00:00Z").copy(accountId = account)))

        assertEquals("2026-11-09T00:00:00Z", facts.factsOf(account).single().retrievedAt)
    }

    @Test
    fun `an older reading never moves the date backwards`() = runTest {
        val account = accounts.upsertAccount(Account(name = "Acme"))
        facts.saveFacts(listOf(fact("f1", "2026-11-09T00:00:00Z").copy(accountId = account)))
        facts.saveFacts(listOf(fact("f1", "2026-11-01T00:00:00Z").copy(accountId = account)))
        assertEquals("2026-11-09T00:00:00Z", facts.factsOf(account).single().retrievedAt)
    }

    @Test
    fun `chaque compte a autant de faits que la page en montre`() = runTest {
        val acme = accounts.upsertAccount(Account(name = "Acme"))
        val globex = accounts.upsertAccount(Account(name = "Globex"))
        val empty = accounts.upsertAccount(Account(name = "Initech"))
        val recent = "2026-11-09T00:00:00Z"
        facts.saveFacts(
            listOf(
                // The same rating read twice, with other numbers: one fact
                fact("a1", recent).copy(accountId = acme, statement = "Note 4.3 sur 1 234 avis"),
                fact("a2", "2026-11-01T00:00:00Z").copy(accountId = acme, statement = "Note 4.1 sur 1 198 avis"),
                fact("a3", recent).copy(accountId = acme, statement = "Note 4.3 sur 1 234 avis", sourceUrl = "https://elsewhere/acme"),
                fact("a4", recent).copy(accountId = acme, statement = "Note 4.3 sur 1 234 avis", kind = FactKind.APP_METADATA),
                // Outside the 120 day window
                fact("a5", "2026-05-01T00:00:00Z").copy(accountId = acme, statement = "Trop ancien"),
                fact("g1", recent).copy(accountId = globex),
            ),
        )
        assertEquals(mapOf(acme to 3, globex to 1), facts.factCounts())
        for (account in listOf(acme, globex, empty)) assertEquals(facts.factsOf(account).latestPerTopic().size, facts.factCounts()[account] ?: 0)
    }

    @Test
    fun `a state signal read again replaces the previous reading, an event signal accumulates`() = runTest {
        val account = accounts.upsertAccount(Account(name = "Acme"))
        fun s(type: SignalType, at: String) = Signal(account, type, 0.7, at, listOf("f"))

        facts.saveSignals(listOf(s(SignalType.HIRING_MOBILE, "2026-11-01T00:00:00Z"), s(SignalType.PUBLIC_TENDER, "2026-11-01T00:00:00Z")))
        facts.saveSignals(listOf(s(SignalType.HIRING_MOBILE, "2026-11-09T00:00:00Z"), s(SignalType.PUBLIC_TENDER, "2026-11-09T00:00:00Z")))

        val stored = facts.signalsOf(account)
        assertEquals(listOf("2026-11-09T00:00:00Z"), stored.filter { it.type == SignalType.HIRING_MOBILE }.map { it.observedAt })
        assertEquals(2, stored.count { it.type == SignalType.PUBLIC_TENDER })
    }

    @Test
    fun `signals older than the score window are purged`() = runTest {
        val account = accounts.upsertAccount(Account(name = "Acme"))
        facts.saveSignals(
            listOf(
                Signal(account, SignalType.FUNDING, 0.5, now.minus(200, java.time.temporal.ChronoUnit.DAYS).toString(), emptyList()),
                Signal(account, SignalType.FUNDING, 0.5, now.minus(10, java.time.temporal.ChronoUnit.DAYS).toString(), listOf("recent")),
            ),
        )

        assertEquals(1, facts.purgeOldSignals())

        assertEquals(listOf("recent"), facts.signalsOf(account, maxAgeDays = 1000).single().factIds)
    }
}
