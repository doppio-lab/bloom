package lab.doppio.bloom.core.usecase

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SetContactLinkedinTest {
    private val contacts = FakeContactRepository()
    private val set = SetContactLinkedin(contacts)
    private val profile = "https://www.linkedin.com/in/jane"

    @Test
    fun `le profil est enregistré sans toucher au reste du contact`() = runTest {
        val jane = contacts.add()
        assertEquals(SetContactLinkedin.Result.SAVED, set(jane.id, " $profile "))
        assertEquals(jane.copy(linkedinUrl = profile), contacts.contact(jane.id))
    }

    @Test
    fun `une adresse vide retire le profil`() = runTest {
        val jane = contacts.add()
        contacts.updateContactLinkedin(jane.id, profile)
        assertEquals(SetContactLinkedin.Result.REMOVED, set(jane.id, "  "))
        assertEquals(jane, contacts.contact(jane.id))
    }

    @Test
    fun `une adresse hors de LinkedIn est refusée et le profil connu reste`() = runTest {
        val jane = contacts.add()
        contacts.updateContactLinkedin(jane.id, profile)
        assertFailsWith<IllegalArgumentException> { set(jane.id, "https://evil.test/linkedin.com/in/jane") }
        assertEquals(profile, contacts.contact(jane.id)?.linkedinUrl)
    }

    @Test
    fun `un contact inconnu répond introuvable`() = runTest {
        assertEquals(SetContactLinkedin.Result.NOT_FOUND, set(99, profile))
    }
}
