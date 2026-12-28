package lab.doppio.bloom.core.usecase

import java.time.Clock
import kotlinx.serialization.Serializable
import lab.doppio.bloom.core.discovery.CompanyNames
import lab.doppio.bloom.core.discovery.Csv
import lab.doppio.bloom.core.discovery.ImportColumns
import lab.doppio.bloom.core.discovery.Targeting
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.CompanyIds
import lab.doppio.bloom.core.model.Contact
import lab.doppio.bloom.core.model.EmailAddress
import lab.doppio.bloom.core.model.EventType
import lab.doppio.bloom.core.model.ImportPayload
import lab.doppio.bloom.core.model.Limits
import lab.doppio.bloom.core.model.LinkedinProfile
import lab.doppio.bloom.core.model.Market
import lab.doppio.bloom.core.model.Sector
import lab.doppio.bloom.core.port.AccountRepository
import lab.doppio.bloom.core.port.ContactRepository
import lab.doppio.bloom.core.port.EventRepository
import lab.doppio.bloom.core.port.FactRepository
import lab.doppio.bloom.core.port.ReplyRepository
import lab.doppio.bloom.core.scoring.Scoring

@Serializable data class ImportReport(val created: Int, val updated: Int, val contacts: Int, val errors: List<String>)

/**
 * Import de ta propre liste (réseau, anciens clients, salons). CSV avec en-tête, virgule ou point-virgule :
 * name, domain, siren, ios_app_id, sector, headcount, warm_path, contact_name, contact_role, contact_email, contact_linkedin
 * (the French names of those columns work too: nom, site web, fonction, e-mail...), see [ImportColumns].
 */
class ImportAccounts(
    private val accountRepo: AccountRepository,
    private val factRepo: FactRepository,
    private val contactRepo: ContactRepository,
    private val replyRepo: ReplyRepository,
    private val eventRepo: EventRepository,
    private val clock: Clock,
) {
    suspend operator fun invoke(csv: String): ImportReport {
        val raw = Csv.parse(csv)
        val rows = raw.map(ImportColumns::rename)
        // A file with no name column would otherwise report every line as « nom manquant »: say it once, with what was read
        if (rows.isNotEmpty() && rows.none { ImportColumns.NAME in it }) {
            return ImportReport(0, 0, 0, listOf(UseCaseMessages.importMissingNameColumn(raw.first().keys.filter { it.isNotBlank() })))
        }
        var created = 0; var updated = 0; var contacts = 0
        val errors = mutableListOf<String>()
        val knownSlugs = accountRepo.accountsByScore(Limits.IMPORT_KNOWN_ACCOUNTS).map { CompanyNames.normalize(it.account.name) }.toMutableSet()
        rows.forEachIndexed { i, r ->
            val line = i + 2
            val name = r["name"].orEmpty()
            if (name.isBlank()) { errors += UseCaseMessages.importMissingName(line); return@forEachIndexed }
            runCatching {
                val existed = !knownSlugs.add(CompanyNames.normalize(name))
                val account = Account(
                    name = name,
                    domain = CompanyNames.domainOf(r["domain"]) ?: r["domain"]?.takeIf { it.contains('.') }?.lowercase(),
                    siren = r["siren"]?.filter { it.isDigit() }?.takeIf { it.length == CompanyIds.SIREN_DIGITS },
                    sector = r["sector"]?.uppercase()?.let { s -> Sector.entries.firstOrNull { it.name == s } } ?: Sector.OTHER,
                    market = Market.FR,
                    headcount = r["headcount"]?.toIntOrNull(),
                    iosAppId = r["ios_app_id"]?.toLongOrNull(),
                    warmPath = r["warm_path"]?.takeIf { it.isNotBlank() },
                    source = "import",
                )
                val id = accountRepo.upsertAccount(account)
                if (existed) updated++ else created++
                // The stored account, not the row: the file may give only some of its fields
                val stored = accountRepo.account(id) ?: account.copy(id = id)
                accountRepo.saveScore(Scoring.score(stored, factRepo.signalsOf(id), clock.instant(), factRepo.factsOf(id)))
                val contactName = r["contact_name"].orEmpty()
                if (contactName.isNotBlank()) {
                    val email = EmailAddress.orNull(r["contact_email"])
                    if (email != null && replyRepo.isSuppressed(email)) {
                        errors += UseCaseMessages.importContactOptedOut(line, email)
                    } else {
                        contactRepo.addContact(
                            Contact(
                                accountId = id, fullName = contactName, role = r["contact_role"].orEmpty().ifBlank { UseCaseMessages.UNKNOWN_ROLE },
                                persona = Targeting.personaFromRole(r["contact_role"].orEmpty()), email = email,
                                // A profile that is not one is dropped: it must not cost the whole line
                                linkedinUrl = LinkedinProfile.normalize(r["contact_linkedin"]),
                                dataSource = UseCaseMessages.SOURCE_IMPORTED_LIST,
                            ),
                        )
                        contacts++
                    }
                }
            }.onFailure { errors += UseCaseMessages.importRowFailed(line, it.message) }
        }
        eventRepo.logEvent(EventType.IMPORT, payload = ImportPayload(created, updated, contacts).toJson())
        return ImportReport(created, updated, contacts, errors)
    }
}
