package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.discovery.ImportColumns
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.port.AccountRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImportAccountsTest {
    private val contacts = FakeContactRepository()
    private val saved = mutableListOf<Account>()
    private val accounts = object : AccountRepository by FakeAccountRepository() {
        override suspend fun upsertAccount(a: Account): AccountId { saved += a; return saved.size.toLong() }
    }
    private val import = ImportAccounts(accounts, FakeFactRepository(), contacts, FakeReplyRepository(), FakeEventRepository(), clockAt(WEDNESDAY_MORNING))

    @Test
    fun `un export français est lu avec ses propres en-têtes`() = runTest {
        val report = import(
            "Société;Site web;Secteur;Effectif;Interlocuteur;Fonction;E-mail\n" +
                "Acme;https://www.acme.test/accueil;BANK_INSURANCE;120;Jane Doe;CTO;jane@acme.test\n",
        )
        assertEquals(emptyList(), report.errors)
        assertEquals(1, report.created)
        assertEquals(1, report.contacts)
        val account = saved.single()
        assertEquals("Acme", account.name)
        assertEquals("acme.test", account.domain)
        assertEquals(120, account.headcount)
        val contact = contacts.contacts.values.single()
        assertEquals("Jane Doe", contact.fullName)
        assertEquals("CTO", contact.role)
        assertEquals("jane@acme.test", contact.email)
    }

    @Test
    fun `les en-têtes documentés fonctionnent toujours`() = runTest {
        val report = import("name,domain,contact_name,contact_email\nAcme,acme.test,Jane,jane@acme.test\n")
        assertEquals(emptyList(), report.errors)
        assertEquals("acme.test", saved.single().domain)
        assertEquals("jane@acme.test", contacts.contacts.values.single().email)
    }

    @Test
    fun `un profil hors de LinkedIn est laissé de côté, la ligne et son contact sont importés`() = runTest {
        val report = import(
            "name,contact_name,contact_linkedin\n" +
                "Acme,Jane,https://www.linkedin.com/in/jane\n" +
                "Beta,Joe,https://evil.test/linkedin.com/in/joe\n" +
                "Gamma,Ann,linkedin.com/in/ann\n",
        )
        assertEquals(emptyList(), report.errors)
        assertEquals(3, report.contacts)
        assertEquals(listOf("https://www.linkedin.com/in/jane", null, null), contacts.contacts.values.map { it.linkedinUrl })
    }

    @Test
    fun `un fichier sans colonne du nom le dit une fois, avec les colonnes lues`() = runTest {
        val report = import("Truc,Machin\nAcme,Foo\nBeta,Bar\nGamma,Baz\n")
        assertEquals(0, report.created)
        assertEquals(1, report.errors.size)
        assertTrue("truc, machin" in report.errors.single(), report.errors.single())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `deux colonnes de même sens, la première renseignée gagne`() {
        val row = ImportColumns.rename(mapOf("contact" to "", "contact_name" to "Jane", "nom du contact" to "Joe"))
        assertEquals("Jane", row["contact_name"])
    }

    @Test
    fun `les en-têtes ignorent la casse, les accents et la ponctuation`() {
        assertEquals("domain", ImportColumns.canonical(" Site-Web "))
        assertEquals("name", ImportColumns.canonical("RAISON SOCIALE"))
        assertEquals("contact_email", ImportColumns.canonical("Courriel"))
        assertEquals("autre_colonne", ImportColumns.canonical("Autre colonne"))
    }
}
