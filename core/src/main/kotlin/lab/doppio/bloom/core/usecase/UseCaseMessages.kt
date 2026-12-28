package lab.doppio.bloom.core.usecase

/**
 * What the use cases say to the dashboard (validation errors, import report lines) and what they store for people
 * to read later (where a contact came from, why an address is suppressed).
 */
internal object UseCaseMessages {
    // --- AddContact ---------------------------------------------------------------------------------
    const val NAME_AND_ROLE_REQUIRED = "Nom et rôle sont obligatoires"
    const val PERSON_OPTED_OUT = "Cette personne s'est opposée à la prospection"

    // --- Where a contact came from (stored as Contact.dataSource) ---------------------------------
    const val SOURCE_REGISTRY_OFFICER = "Annuaire des entreprises (dirigeant publié au registre)"
    const val SOURCE_MANUAL_ENTRY = "saisie manuelle (profil public LinkedIn ou site de l'entreprise)"
    const val SOURCE_IMPORTED_LIST = "import de la liste Doppio"
    fun sourceDropcontact(qualification: String) = "Dropcontact ($qualification) à partir du nom saisi"

    // --- ImportAccounts -----------------------------------------------------------------------------
    /** Role stored when the imported contact has none. */
    const val UNKNOWN_ROLE = "inconnu"
    fun importMissingName(line: Int) = "ligne $line : nom manquant"
    fun importMissingNameColumn(found: List<String>) =
        "colonne « name » introuvable (« nom » ou « entreprise » conviennent aussi), colonnes lues : ${found.joinToString(", ").ifBlank { "aucune" }}"
    fun importContactOptedOut(line: Int, email: String) = "ligne $line : $email s'est opposé à la prospection, contact ignoré"
    fun importRowFailed(line: Int, message: String?) = "ligne $line : $message"

    // --- Suppression reasons (stored with the suppressed address) -----------------------------------
    const val BOUNCE_SUMMARY = "Rebond : adresse invalide"
    const val SUPPRESSED_BOUNCE = "rebond"
    const val SUPPRESSED_UNSUBSCRIBE_LINK = "lien de désinscription"
    const val SUPPRESSED_BY_HAND = "opposition notée à la main"
    fun suppressedByReply(summary: String) = "réponse : $summary"

    const val UNSUBSCRIBE_MAIL_SUMMARY = "Demande de désinscription par email"

    // --- ProcessReplies -----------------------------------------------------------------------------
    /** The page shows this summary and not the message, which may well be an opposition. */
    const val UNREAD_REPLY_SUMMARY =
        "Bloom n'a pas réussi à classer ce message : ouvrez-le dans votre boîte mail, il demande peut-être à ne plus être contacté"

    // --- SendNextApproved ---------------------------------------------------------------------------
    fun uncertainSend(reason: String) = "Envoi incertain, vérifier la boîte d'envoi avant de relancer : $reason"

    // --- PrepareDemandReply -------------------------------------------------------------------------
    const val DEMAND_TEXT_REQUIRED = "Collez le texte de la demande pour préparer la réponse"
    const val DEMAND_TEXT_TOO_SHORT = "Le texte collé est trop court pour préparer une réponse"

    /** Kept with the failed try when the writer hands back nothing, repairs included. */
    const val DEMAND_REPLY_EMPTY = "Le modèle a rendu une réponse vide"

    /** Added to the cautions of a reply that names an app the research found: what is said of a third party is checked by a person. */
    fun namedApp(name: String) = "La réponse cite l'application « $name » : vérifier ce qui en est dit"

    // --- ResearchDemand: what a finding says, shown to the writer and on the card -------------------
    fun appFinding(name: String, seller: String?, rating: Double?, ratingCount: Long?): String =
        "« $name »" + (seller?.let { " ($it)" } ?: "") +
            if (rating != null && ratingCount != null && ratingCount > 0) " : ${"%.1f".format(java.util.Locale.FRANCE, rating)}/5 sur $ratingCount avis" else " : pas encore noté"
}
