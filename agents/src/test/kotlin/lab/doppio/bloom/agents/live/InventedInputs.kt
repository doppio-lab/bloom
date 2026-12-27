package lab.doppio.bloom.agents.live

import lab.doppio.bloom.agents.FakeWebPages
import lab.doppio.bloom.agents.LlmProvider
import lab.doppio.bloom.agents.ProviderAnswers
import lab.doppio.bloom.core.model.Demand
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.port.WebLink

/** What the live tests give to a real model. Everything is invented: no prospect, no real site, no address that exists. */
object InventedInputs {
    const val DOMAIN = "acme.test"
    private const val HOME = "https://acme.test"
    private const val CAREERS = "https://acme.test/carrieres"
    private const val BLOG = "https://acme.test/blog/refonte-mobile"
    private const val CONTACT = "https://acme.test/contact"
    const val HIRING_QUOTE = "Notre équipe mobile recrute un développeur Android en CDI."

    private const val HOME_TEXT = "Acme, l'assurance vélo simple. Assurez votre vélo en trois minutes, depuis votre téléphone. " +
        "Notre application mobile sert 40 000 clients partout en France. Déclarez un vol, suivez votre dossier et parlez à un conseiller. " +
        "Acme est une société indépendante, installée à Nantes depuis 2016. Découvrez nos offres d'emploi et notre blog technique."

    private val menu = listOf(WebLink("Carrières", CAREERS), WebLink("Blog : notre refonte mobile", BLOG), WebLink("Contact", CONTACT))

    /** Four pages, the home page with and without its final slash. A new one each time: it counts its reads. */
    fun site() = FakeWebPages(
        mapOf(
            HOME to HOME_TEXT,
            "$HOME/" to HOME_TEXT,
            CAREERS to "Rejoignez Acme. $HIRING_QUOTE Vous travaillerez avec deux développeurs iOS et une designer. " +
                "Nous cherchons aussi un responsable du support client. Télétravail deux jours par semaine.",
            BLOG to "Pourquoi nous réécrivons notre application. Notre première application date de 2017 et ses mises à jour prennent trop de temps. " +
                "Nous réécrivons notre application avec Kotlin Multiplatform, pour une sortie prévue en 2027. " +
                "Le module de paiement plante encore sur certains téléphones Android anciens.",
            CONTACT to "Écrivez-nous depuis le formulaire. Réponse sous deux jours ouvrés.",
        ),
        links = listOf(HOME, "$HOME/").associateWith { menu },
    )

    /** Each reply reaches the model: none is an opposition that the code settles alone. */
    val replies: List<Pair<ReplyIntent, String>> = listOf(
        ReplyIntent.INTERESTED to "Bonjour, le sujet m'intéresse. Envoyez-moi des exemples de projets proches du nôtre.",
        ReplyIntent.INTERESTED to "Votre remarque sur notre application est juste. Dites-m'en plus sur votre façon de travailler.",
        ReplyIntent.MEETING_REQUEST to "Avec plaisir. Êtes-vous disponible jeudi à 10h pour un appel ?",
        ReplyIntent.MEETING_REQUEST to "Voyons-nous en visio mardi prochain à 14h, cela vous convient-il ?",
        ReplyIntent.NOT_NOW to "Pas maintenant, notre budget est bouclé. Recontactez-moi le 15 janvier 2027.",
        ReplyIntent.WRONG_PERSON to "Je ne m'occupe pas du tout du mobile, vous vous êtes trompé de personne.",
        ReplyIntent.REFERRAL to "Voyez plutôt avec Claire Martin, notre directrice produit : claire.martin@acme.test.",
        ReplyIntent.NOT_INTERESTED to "Merci, mais nous avons une équipe interne et ce n'est pas un sujet pour nous.",
        ReplyIntent.UNSUBSCRIBE to "Supprimez mon adresse de votre fichier.",
        ReplyIntent.OUT_OF_OFFICE to "Réponse automatique : je suis en congés jusqu'au 4 janvier, sans accès à mes emails.",
        ReplyIntent.BOUNCE to "Delivery Status Notification (Failure). The address you sent to could not be found. 550 5.1.1 User unknown.",
        ReplyIntent.OTHER to "Bien reçu.",
    )

    val facts = listOf(
        Fact("a1", 1, FactKind.APP_REVIEW, "11 avis sur 30 depuis la version 5.2 mentionnent un crash au paiement", "https://acme.test/avis", "2026-10-10T08:00:00Z"),
        Fact("a2", 1, FactKind.WEB_PAGE, HIRING_QUOTE, CAREERS, "2026-10-10T08:00:00Z"),
        Fact("a3", 1, FactKind.WEB_PAGE, "Nous réécrivons notre application avec Kotlin Multiplatform, pour une sortie prévue en 2027.", BLOG, "2026-10-10T08:00:00Z"),
    )

    val demand = Demand(
        "codeur:900001", "Codeur", "Application mobile de réservation pour un réseau de salles de sport",
        "https://codeur.test/projects/900001-application", "1 000 € à 10 000 €", listOf("Application mobile", "iOS"),
    )
    const val REQUEST = "Nous gérons un réseau de 12 salles de sport et nous cherchons un prestataire pour une application iOS et Android de réservation. " +
        "Nos plannings sont dans un logiciel qui propose une API. Les adhérents doivent pouvoir réserver et annuler un cours."

    /** An exploration of [site] in five tool rounds, as a local model that shows its reasoning would answer. */
    val recordedExploration: List<String> = run {
        fun call(tool: String, arguments: String, thinking: String) = ProviderAnswers.toolCall(LlmProvider.OLLAMA, tool, arguments, thinking)
        listOf(
            call("readPage", """{"url":"$HOME"}""", "L'entreprise est Acme. Je dois commencer par la page d'accueil, puis chercher une page carrières et un blog. Je lis donc la page d'accueil pour voir les liens disponibles."),
            call("readPage", """{"url":"$CAREERS"}""", "La page d'accueil parle d'une application mobile utilisée par 40 000 clients. Il y a une page carrières, un blog et une page de contact. La page carrières est la plus utile pour savoir si l'entreprise recrute."),
            call(
                "recordQuote", """{"url":"$CAREERS","quote":"$HIRING_QUOTE","meaning":"Acme recrute un développeur Android","category":"HIRING"}""",
                "La page dit que l'équipe mobile recrute un développeur Android. C'est une preuve directe d'un besoin mobile. Je dois copier la phrase mot pour mot, avec la catégorie HIRING.",
            ),
            call("readPage", """{"url":"$BLOG"}""", "La citation est enregistrée. Il me reste le blog, dont le titre annonce une refonte mobile. Il peut donner la technologie choisie et la date prévue."),
            call(
                "recordQuote",
                """{"url":"$BLOG","quote":"Nous réécrivons notre application avec Kotlin Multiplatform, pour une sortie prévue en 2027.","meaning":"Refonte en cours","category":"MOBILE_PROJECT"}""",
                "L'article confirme une réécriture complète avec Kotlin Multiplatform pour 2027. C'est un projet mobile en cours, donc la catégorie MOBILE_PROJECT. Je copie la phrase exacte.",
            ),
            ProviderAnswers.text(LlmProvider.OLLAMA, "Acme recrute un développeur Android et réécrit son application."),
        )
    }
}
