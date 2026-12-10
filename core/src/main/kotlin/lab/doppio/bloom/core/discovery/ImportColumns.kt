package lab.doppio.bloom.core.discovery

import java.text.Normalizer

/**
 * The column names of the CSV import, read the way people actually write them: a French export says "Nom",
 * "Société", "Site web", "Fonction" or "E-mail" where the documented header says name, domain, contact_role
 * or contact_email. Case, accents, spaces and dashes do not matter.
 */
object ImportColumns {
    /** The name Bloom documents for each column, with the other names it accepts. */
    private val ALIASES: Map<String, List<String>> = mapOf(
        NAME to listOf("nom", "entreprise", "societe", "raison_sociale", "nom_de_l_entreprise", "nom_entreprise", "company", "compte", "organisation"),
        "domain" to listOf("domaine", "site", "site_web", "site_internet", "website", "web", "url"),
        "siren" to listOf("n_siren", "numero_siren"),
        "ios_app_id" to listOf("app_id", "id_app_store", "app_store_id"),
        "sector" to listOf("secteur", "secteur_d_activite"),
        "headcount" to listOf("effectif", "effectifs", "employes", "nombre_d_employes"),
        "warm_path" to listOf("lien_chaud", "relation", "intermediaire"),
        "contact_name" to listOf("contact", "nom_du_contact", "nom_contact", "personne", "interlocuteur"),
        "contact_role" to listOf("fonction", "poste", "role", "titre", "contact_fonction", "contact_poste"),
        "contact_email" to listOf("email", "e_mail", "mail", "courriel", "contact_mail", "email_du_contact"),
        "contact_linkedin" to listOf("linkedin", "profil_linkedin", "url_linkedin", "contact_profil_linkedin"),
    )
    private val CANONICAL: Map<String, String> = ALIASES.flatMap { (canonical, others) -> (others + canonical).map { it to canonical } }.toMap()

    const val NAME = "name"

    /** "Site web" -> "site_web": lower case, no accents, every run of other characters becomes one underscore. */
    fun slug(header: String): String =
        Normalizer.normalize(header.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), "_").trim('_')

    /** The documented name of a header, or its slug when it is none we know (the column is then ignored). */
    fun canonical(header: String): String = slug(header).let { CANONICAL[it] ?: it }

    /** A row of [Csv.parse] with its headers renamed. When two columns mean the same, the first one that has a value wins. */
    fun rename(row: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((header, value) in row) out.merge(canonical(header), value) { kept, next -> kept.ifBlank { next } }
        return out
    }
}
