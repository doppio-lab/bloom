package lab.doppio.bloom.core.port

import lab.doppio.bloom.core.model.InboundMail
import lab.doppio.bloom.core.model.Mailbox

/** The server refused the message, or was never reached: it did not leave, so trying again cannot send it twice. */
class SendRefused(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Sends the outreach emails. Implemented by the SMTP gateway, which refuses in dry run: simulations never reach it. */
interface MailSender {
    /** Chosen before the send and stored with the draft, so a reply can always be matched to it. */
    fun newMessageId(mailbox: Mailbox): String

    /**
     * Sends one plain text email, footer included. Returns its Message-ID. Throws [SendRefused] when the message
     * certainly did not leave; any other exception means nobody knows.
     */
    suspend fun send(
        mailbox: Mailbox,
        to: String,
        subject: String,
        body: String,
        contactId: Long,
        language: String,
        inReplyTo: String?,
        messageId: String,
    ): String
}

/** Reads the replies that landed in the sending mailboxes. Nothing is deleted. */
interface Inbox {
    /**
     * Messages of every mailbox still to look at: the unread ones, and the recent ones already read elsewhere (a reply
     * opened on a phone still stops the sequence). A message given to [markSeen] or [skip] does not come back.
     */
    suspend fun poll(): List<InboundMail>

    /** Marks messages seen once they were processed. */
    suspend fun markSeen(mailboxAddress: String, uids: List<Long>)

    /** Leaves aside messages that have nothing to do with prospecting, exactly as they are in the mailbox. */
    suspend fun skip(mailboxAddress: String, uids: List<Long>)
}
