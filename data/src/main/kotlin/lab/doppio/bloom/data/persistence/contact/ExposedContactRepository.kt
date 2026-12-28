package lab.doppio.bloom.data.persistence.contact

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import lab.doppio.bloom.core.model.AccountId
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.ContactId
import lab.doppio.bloom.core.model.LinkedinProfile
import lab.doppio.bloom.core.model.Persona
import lab.doppio.bloom.core.model.Retention
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.data.persistence.dbQuery
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import lab.doppio.bloom.data.persistence.event.EventsTable
import lab.doppio.bloom.data.persistence.reply.RepliesTable
import lab.doppio.bloom.data.persistence.sequence.EnrollmentsTable
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

class ExposedContactRepository(private val clock: Clock = Clock.systemDefaultZone()) : ContactRepository {

    override suspend fun addContact(c: Contact): ContactId = dbQuery {
        ContactsTable.insert {
            it[accountId] = c.accountId; it[fullName] = c.fullName; it[role] = c.role; it[persona] = c.persona.name
            // A profile link is kept only when it leads to LinkedIn, whatever route the contact comes from
            it[email] = c.email?.lowercase(); it[linkedinUrl] = LinkedinProfile.normalize(c.linkedinUrl)
            it[dataSource] = c.dataSource; it[language] = c.language
        } get ContactsTable.id
    }

    private fun ResultRow.toContact() = Contact(
        id = this[ContactsTable.id], accountId = this[ContactsTable.accountId], fullName = this[ContactsTable.fullName], role = this[ContactsTable.role],
        persona = Persona.valueOf(this[ContactsTable.persona]), email = this[ContactsTable.email], linkedinUrl = this[ContactsTable.linkedinUrl],
        dataSource = this[ContactsTable.dataSource], language = this[ContactsTable.language],
    )

    override suspend fun contact(id: ContactId): Contact? = dbQuery { ContactsTable.selectAll().where { ContactsTable.id eq id }.firstOrNull()?.toContact() }

    override suspend fun contactsOf(accountId: AccountId): List<Contact> = dbQuery { ContactsTable.selectAll().where { ContactsTable.accountId eq accountId }.map { it.toContact() } }

    override suspend fun contactsByAccount(): Map<AccountId, List<Contact>> = dbQuery {
        ContactsTable.selectAll().orderBy(ContactsTable.createdAt, SortOrder.ASC).map { it.toContact() }.groupBy { it.accountId }
    }

    override suspend fun contactByEmail(email: String): Contact? = dbQuery { ContactsTable.selectAll().where { ContactsTable.email eq email.lowercase() }.firstOrNull()?.toContact() }

    override suspend fun updateContactEmail(contactId: ContactId, email: String, source: String) {
        dbQuery { ContactsTable.update({ ContactsTable.id eq contactId }) { it[this.email] = email.lowercase(); it[dataSource] = source } }
    }

    override suspend fun updateContactLinkedin(contactId: ContactId, url: String?) {
        dbQuery { ContactsTable.update({ ContactsTable.id eq contactId }) { it[linkedinUrl] = url } }
    }

    override suspend fun markInbound(contactId: ContactId) {
        dbQuery { ContactsTable.update({ ContactsTable.id eq contactId }) { it[lastInboundAt] = clock.instant() } }
    }

    override suspend fun purgeStaleContacts(now: Instant?): Int = dbQuery {
        val limit = (now ?: clock.instant()).minus(Retention.CONTACT_DAYS, ChronoUnit.DAYS)
        val contactIds = ContactsTable.selectAll()
            .where { (ContactsTable.createdAt.less(limit)) and (ContactsTable.lastInboundAt.isNull() or ContactsTable.lastInboundAt.less(limit)) }
            .map { it[ContactsTable.id] }
        if (contactIds.isEmpty()) return@dbQuery 0
        // Enrollments and drafts follow by cascade, but a reply keeps its row (ON DELETE SET NULL) and events have no
        // foreign key: deleted here, in the same transaction, or the history of a purged contact would stay
        val enrollmentIds = EnrollmentsTable.selectAll().where { EnrollmentsTable.contactId inList contactIds }.map { it[EnrollmentsTable.id] }
        if (enrollmentIds.isNotEmpty()) RepliesTable.deleteWhere { RepliesTable.enrollmentId inList enrollmentIds }
        EventsTable.deleteWhere { EventsTable.contactId inList contactIds }
        ContactsTable.deleteWhere { ContactsTable.id inList contactIds }
    }
}
