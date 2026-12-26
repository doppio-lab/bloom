package lab.doppio.bloom.app.outreach

import kotlin.test.assertFalse
import java.util.Date
import java.time.Instant
import jakarta.mail.Flags
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.app.testConfig
import lab.doppio.bloom.core.model.Mailbox
import lab.doppio.bloom.core.port.SendRefused
import org.eclipse.angus.mail.smtp.SMTPSendFailedException
import java.net.SocketTimeoutException
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The parts of the SMTP and IMAP adapters that decide something, without a mail server. */
class MailTest {
    private fun smtp(code: Int) = SMTPSendFailedException(".", code, "$code réponse", null, emptyArray(), emptyArray(), emptyArray())

    @Test
    fun `seule une réponse d'erreur du serveur est un refus`() {
        assertIs<SendRefused>(sendOutcome(smtp(550)))
        assertIs<SendRefused>(sendOutcome(smtp(421)))
        val lost = smtp(-1)
        assertEquals<Exception>(lost, sendOutcome(lost))
        val timeout = MessagingException("Exception reading response", SocketTimeoutException("Read timed out"))
        assertEquals<Exception>(timeout, sendOutcome(timeout))
    }

    @Test
    fun `un email part à une seule adresse`() {
        assertEquals("jane@acme.test", singleRecipient("jane@acme.test").address)
        for (bad in listOf("jane@acme.test, joe@acme.test", "jane", "")) assertFailsWith<SendRefused>(bad) { singleRecipient(bad) }
    }

    @Test
    fun `chaque connexion mail a ses trois délais`() {
        for (protocol in listOf("smtp", "imaps")) {
            assertEquals(
                setOf("mail.$protocol.connectiontimeout", "mail.$protocol.timeout", "mail.$protocol.writetimeout"),
                mailTimeouts(protocol).keys,
            )
            assertTrue(mailTimeouts(protocol).values.all { it.toInt() > 0 })
        }
    }

    @Test
    fun `une réponse HTML garde ses lignes et perd le message cité`() {
        val html = "<div>Oui, avec plaisir.</div><div>Mardi ?<br>Jane</div>" +
            "<div class=\"gmail_quote\"><div>Le lun. 3 nov., Renaud a écrit :</div><blockquote>Bonjour Jane</blockquote></div>"
        val message = MimeMessage(Session.getInstance(Properties())).apply { setContent(html, "text/html; charset=utf-8"); saveChanges() }
        assertEquals("Oui, avec plaisir.\n\nMardi ?\nJane".replace("\n\n", "\n"), textOf(message).replace(Regex("\n+"), "\n"))
    }

    @Test
    fun `la relève prend les messages non lus et les récents déjà lus ailleurs`() {
        val since = Instant.parse("2026-11-01T00:00:00Z")
        class Received(val at: Instant, seen: Boolean) : MimeMessage(Session.getInstance(Properties())) {
            init { setFlag(Flags.Flag.SEEN, seen) }
            override fun getReceivedDate(): Date = Date.from(at)
        }
        val term = toRead(since)
        assertTrue(term.match(Received(since.minusSeconds(90 * 86_400), seen = false)), "unread, however old")
        assertTrue(term.match(Received(since.plusSeconds(2 * 86_400), seen = true)), "read on a phone two days later")
        assertFalse(term.match(Received(since.minusSeconds(2 * 86_400), seen = true)), "read long ago")
    }

    @Test
    fun `en mode test, la passerelle refuse d'envoyer au lieu de faire semblant`() = runTest {
        val config = testConfig().mail
        assertTrue(config.dryRun)
        val gateway = EmailGateway(config, UnsubscribeTokens("fedcba9876543210"))
        val error = assertFailsWith<SendRefused> {
            gateway.send(Mailbox("a@doppio.test", "pw", "A"), "jane@acme.test", "Objet", "Bonjour", 7, "fr", null, "<id@doppio.test>")
        }
        assertTrue("DRY_RUN" in error.message.orEmpty(), error.message)
    }
}
