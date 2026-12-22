package lab.doppio.bloom.app.outreach

import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lab.doppio.bloom.core.model.Mailbox
import lab.doppio.bloom.core.port.MailSender
import lab.doppio.bloom.core.port.SendRefused
import org.eclipse.angus.mail.smtp.SMTPSendFailedException
import org.slf4j.LoggerFactory
import java.util.Properties
import java.util.UUID

class EmailGateway(private val config: MailConfig, private val tokens: UnsubscribeTokens) : MailSender {
    private val log = LoggerFactory.getLogger(javaClass)

    private fun session(mailbox: Mailbox): Session = Session.getInstance(
        Properties().apply {
            put("mail.smtp.host", config.smtpHost)
            put("mail.smtp.port", config.smtpPort.toString())
            put("mail.smtp.auth", "true")
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.starttls.required", "true")
            putAll(mailTimeouts("smtp"))
        },
        object : jakarta.mail.Authenticator() {
            override fun getPasswordAuthentication() = jakarta.mail.PasswordAuthentication(mailbox.address, mailbox.password)
        },
    )

    /** The one-click unsubscribe link of a contact, used in the footer and in the List-Unsubscribe header. */
    private fun unsubscribeUrl(contactId: Long): String = "${config.publicBaseUrl}/u/${tokens.tokenFor(contactId)}"

    fun footer(contactId: Long, language: String): String {
        val url = unsubscribeUrl(contactId)
        return if (language == "en") MailTexts.footerEn(config.legalFooterEn, url) else MailTexts.footerFr(config.legalFooterFr, url)
    }

    override fun newMessageId(mailbox: Mailbox): String = "<${UUID.randomUUID()}@${mailbox.address.substringAfter('@')}>"

    /**
     * Envoie un email texte brut (meilleure délivrabilité que du HTML en prospection, et pas de pixel de suivi).
     * Renvoie le Message-ID, qui sert à rattacher les réponses à l'inscription.
     */
    override suspend fun send(
        mailbox: Mailbox,
        to: String,
        subject: String,
        body: String,
        contactId: Long,
        language: String,
        inReplyTo: String?,
        messageId: String,
    ): String = withContext(Dispatchers.IO) {
        val unsubscribeUrl = unsubscribeUrl(contactId)
        val fullBody = body + footer(contactId, language)

        if (config.dryRun) {
            log.info("[DRY RUN] {} -> {} | {}\n{}", mailbox.address, to, subject, fullBody)
            return@withContext messageId
        }
        val session = session(mailbox)
        val msg = object : MimeMessage(session) {
            override fun updateMessageID() { setHeader("Message-ID", messageId) }
        }
        msg.setFrom(InternetAddress(mailbox.address, mailbox.displayName, "UTF-8"))
        msg.setRecipient(Message.RecipientType.TO, singleRecipient(to))
        msg.setSubject(if (inReplyTo != null && !subject.startsWith("Re:")) "Re: $subject" else subject, "UTF-8")
        msg.setText(fullBody, "UTF-8", "plain")
        // RFC 8058 : désinscription en un clic, exigée par Gmail et Yahoo pour les expéditeurs en volume
        msg.setHeader("List-Unsubscribe", "<$unsubscribeUrl>, <mailto:${mailbox.address}?subject=unsubscribe>")
        msg.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click")
        if (inReplyTo != null) {
            msg.setHeader("In-Reply-To", inReplyTo)
            msg.setHeader("References", inReplyTo)
        }
        msg.saveChanges()
        val transport = session.getTransport("smtp")
        try {
            // Nothing was handed over yet: a server that cannot be reached or refuses the password is safe to retry
            try { transport.connect() } catch (e: MessagingException) { throw SendRefused(e.message ?: "connexion SMTP impossible", e) }
            try { transport.sendMessage(msg, msg.allRecipients) } catch (e: MessagingException) { throw sendOutcome(e) }
        } finally {
            // The message is already accepted or refused: a failed goodbye changes nothing
            runCatching { transport.close() }
        }
        messageId
    }
}

/** Jakarta Mail waits forever by default: a silent server would freeze the send or the reply loop until a restart. */
internal fun mailTimeouts(protocol: String): Map<String, String> = mapOf(
    "mail.$protocol.connectiontimeout" to "15000",
    "mail.$protocol.timeout" to "60000",
    "mail.$protocol.writetimeout" to "60000",
)

/** Exactly one address: a list typed in the email field would send the message to everyone on it. */
internal fun singleRecipient(to: String): InternetAddress =
    try { InternetAddress(to).apply { validate() } } catch (e: AddressException) { throw SendRefused("adresse invalide : ${e.message}", e) }

/** An answer of the server (4xx, 5xx) is a refusal. A timeout or a cut connection says nothing about the message. */
internal fun sendOutcome(e: MessagingException): Exception =
    if (e is SMTPSendFailedException && e.returnCode in 400..599) SendRefused(e.message ?: "refus SMTP ${e.returnCode}", e) else e
