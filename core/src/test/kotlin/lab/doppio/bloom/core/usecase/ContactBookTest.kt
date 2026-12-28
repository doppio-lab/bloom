package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.port.AccountRow
import lab.doppio.bloom.core.port.FactRepository
import kotlin.test.Test
import kotlin.test.assertEquals

class ContactBookTest {
    private val accounts = FakeAccountRepository(
        listOf(Account(10, "Acme", domain = "acme.test"), Account(11, "Globex")).map { AccountRow(it, 70, 0, 0, 0, null, emptyList(), null) },
    )
    private val contacts = FakeContactRepository()
    private val facts = FakeFactRepository()
    private var countReads = 0
    private val counting = object : FactRepository by facts {
        override suspend fun factCounts(maxAgeDays: Long) = facts.factCounts(maxAgeDays).also { countReads++ }
    }
    private val book = ContactBook(accounts, contacts, FakeOfficerRepository(), FakeSequenceRepository(), counting)

    @Test
    fun `une entrée donne le site du compte et le nombre de ses faits, lus en une seule fois`() = runTest {
        facts.facts = listOf(Fact("f1", 10, FactKind.APP_REVIEW, "Un crash au paiement", "https://x.test", "2026-11-01T08:00:00Z"))
        val entries = book().associateBy { it.name }
        assertEquals("acme.test" to 1, entries.getValue("Acme").let { it.domain to it.factCount })
        assertEquals(null to 0, entries.getValue("Globex").let { it.domain to it.factCount })
        assertEquals(1, countReads)
    }

    @Test
    fun `la recherche LinkedIn n'est proposée que pour une personne sans profil`() = runTest {
        val jane = contacts.add(name = "Jane Doe")
        contacts.add(email = "max@acme.test", name = "Max Roe")
        contacts.updateContactLinkedin(jane.id, "https://www.linkedin.com/in/jane")
        assertEquals(
            mapOf("Jane Doe" to null, "Max Roe" to "https://www.linkedin.com/search/results/people/?keywords=Max+Roe+Acme"),
            book().single { it.name == "Acme" }.contacts.associate { it.contact.fullName to it.linkedinSearchUrl },
        )
    }
}
