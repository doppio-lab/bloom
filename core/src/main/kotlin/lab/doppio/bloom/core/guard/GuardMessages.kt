package lab.doppio.bloom.core.guard

/** The detail line of every violation the guards raise: what the reviewer reads next to a blocked draft or reply. */
object GuardMessages {
    const val EM_DASH = "remplacer par une virgule, un point ou des parenthèses"
    const val EMOJI = "aucun emoji en prospection"
    const val EXCLAMATION = "ton trop vendeur"
    const val EMPTY_BODY = "le message est vide"
    const val SUBJECT_MISSING = "objet manquant"
    const val FAKE_REPLY_PREFIX = "faux « Re: » interdit"
    const val NO_EVIDENCE = "le premier email doit s'appuyer sur au moins un fait sourcé"
    const val NO_LINK_IN_FIRST_EMAIL = "pas de lien dans le premier email (délivrabilité)"
    const val NO_QUESTION = "aucune question : terminer par une demande simple"
    const val TOO_MANY_QUESTIONS = "trop de questions, en garder une"

    fun bannedPhrase(phrase: String) = "expression interdite : « $phrase »"
    fun emailTooLong(words: Int, max: Int) = "$words mots, maximum $max pour cette étape"
    fun subjectTooLong(words: Int, min: Int, max: Int) = "objet de $words mots, viser $min à $max"
    fun linkedinTooLong(chars: Int, max: Int) = "$chars caractères, maximum $max pour une note LinkedIn"
    fun unknownCitation(factId: String) = "la citation F:$factId ne correspond à aucun fait du dossier"
    fun unsourcedNumber(number: String) = "« $number » n'apparaît dans aucun fait cité"
    fun unknownReference(key: String?) = "référence inconnue : $key"
    fun irrelevantReference(client: String) = "$client n'est pas pertinent pour ce secteur et cette offre"
    fun undeclaredReference(client: String) = "$client est cité sans être déclaré comme référence"
    fun uncitableReferenceDetail(client: String) = "$client : vérifier que le détail est citable"
    fun externalLink(url: String) = "lien externe non autorisé : $url"

    // --- Replies to marketplace demands (DemandReplyGuard) --------------------------------------------
    const val NO_CONTACT_DETAILS = "ni lien, ni email, ni téléphone : l'échange reste sur la plateforme"
    fun replyTooLong(words: Int, max: Int) = "$words mots, maximum $max pour une réponse"
    fun superlative(phrase: String) = "superlatif interdit : « $phrase »"
    fun numberNotInRequest(number: String) = "« $number » n'apparaît ni dans la demande ni dans la preuve de la référence"
    fun pricedCommitment(text: String) = "prix ou délai chiffré interdit : « $text »"
    fun namedAppCriticised(app: String) = "ne rien dire contre « $app », seulement ce que sa fiche dit"
    fun referenceWithoutPublicProof(client: String) = "$client n'a pas d'étude de cas publique, ne pas le citer"

    // --- What the code spots in the text of a demand (DemandTraps) -------------------------------------
    const val TRAP_FLUTTER = "La demande cite Flutter, que Doppio ne pratique pas"
    const val TRAP_REACT_NATIVE = "La demande cite React Native, que Doppio ne pratique pas"
    const val TRAP_NO_CODE = "La demande cite un outil no-code, que Doppio ne pratique pas"
    const val TRAP_FREELANCE = "La demande dit chercher un freelance, Doppio est un studio"
    const val TRAP_AI_REPLIES = "La demande parle de réponses générées par IA, à relire avant de coller"
}
