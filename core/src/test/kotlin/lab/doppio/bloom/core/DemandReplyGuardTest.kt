package lab.doppio.bloom.core

import lab.doppio.bloom.core.guard.DemandReplyGuard
import lab.doppio.bloom.core.guard.DemandReplyGuardInput
import lab.doppio.bloom.core.guard.MessageGuard
import lab.doppio.bloom.core.guard.NamedApps
import lab.doppio.bloom.core.guard.Severity
import lab.doppio.bloom.core.model.DemandReplyLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The deterministic check applied to a reply prepared for a marketplace demand, with its exact French details. */
class DemandReplyGuardTest {
    private val request = "Application mobile de réservation pour un réseau de 12 salles de sport. Budget : 8 000 €. " +
        "Livraison souhaitée sous trois mois. Nous travaillons déjà avec Decathlon."

    private val sober = "Bonjour, vous voulez une application de réservation pour vos salles de sport. " +
        "Nous proposons de commencer par la réservation d'un créneau, utilisable sans réseau. " +
        "Doppio Lab est un studio mobile à Paris. Par quelle salle voulez-vous commencer ?"

    private fun check(body: String, ref: String? = null, text: String = request): List<String> =
        DemandReplyGuard.check(DemandReplyGuardInput(body, text, ref)).map { it.toString() }

    @Test
    fun `une réponse sobre dans les limites passe sans violation`() {
        assertEquals(emptyList(), check(sober))
    }

    @Test
    fun `le tiret cadratin, les emojis et les expressions interdites gardent les messages du garde-fou`() {
        assertEquals(
            listOf(
                "[BLOCK] tiret-cadratin : remplacer par une virgule, un point ou des parenthèses",
                "[BLOCK] emoji : aucun emoji en prospection",
                "[BLOCK] vocabulaire : expression interdite : « leader »",
                "[WARN] exclamation : ton trop vendeur",
            ),
            check("Un leader \u2014 😀 ! Un échange ?"),
        )
    }

    @Test
    fun `un superlatif est bloqué`() {
        assertEquals(
            listOf("[BLOCK] superlatif : superlatif interdit : « le meilleur »"),
            check("Nous sommes le meilleur studio. Un échange ?"),
        )
    }

    @Test
    fun `une réponse de plus de 220 mots est bloquée`() {
        val max = "mot ".repeat(219) + "fin?"
        assertEquals(emptyList(), check(max))
        assertEquals(listOf("[BLOCK] longueur : 221 mots, maximum 220 pour une réponse"), check("mot $max"))
    }

    @Test
    fun `un lien, un email ou un téléphone sont bloqués`() {
        val detail = "[BLOCK] coordonnées : ni lien, ni email, ni téléphone : l'échange reste sur la plateforme"
        assertEquals(listOf(detail), check("Voir https://example.com/x. Un échange ?"))
        assertEquals(listOf(detail), check("Notre site : doppio-lab.com. Un échange ?"))
        assertEquals(listOf(detail), check("Écrivez à hello@doppio.test. Un échange ?"))
        assertTrue(detail in check("Appelez le 06 12 34 56 78. Un échange ?"))
    }

    @Test
    fun `un chiffre absent de la demande et de la preuve de la référence est bloqué`() {
        assertEquals(
            listOf("[BLOCK] chiffre-non-sourcé : « 40 » n'apparaît ni dans la demande ni dans la preuve de la référence"),
            check("Nous avons livré 40 applications. Un échange ?"),
        )
    }

    @Test
    fun `un chiffre repris de la demande, de la preuve, des chiffres du studio ou de la liste toujours permise passe`() {
        assertEquals(emptyList(), check("Vos 12 salles, d'abord. Un échange ?"))
        assertEquals(
            emptyList(),
            check("Pour PlayGuide, 55 000 aires de jeux dans quatre pays. Un échange ?", ref = "playguide"),
        )
        assertEquals(emptyList(), check("Trois ingénieurs, plus de 10 ans de métier chacun, dix ans au moins. Un échange ?"))
        assertEquals(emptyList(), check("En 2 étapes. Un échange ?"))
    }

    @Test
    fun `un prix ou un délai chiffré est bloqué même avec un petit nombre, sauf s'il reprend la demande`() {
        assertEquals(
            listOf("[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « 2 semaines »"),
            check("Une première version en 2 semaines. Un échange ?"),
        )
        assertEquals(
            listOf("[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « deux semaines »"),
            check("Une version toutes les deux semaines. Un échange ?"),
        )
        assertEquals(emptyList(), check("Votre budget de 8 000 € et vos trois mois cadrent le périmètre. Un échange ?"))
    }

    @Test
    fun `un chiffre trouvé par la recherche peut être repris, pas un prix ni un délai`() {
        val research = "« Resa Sport » (Resa SAS) : 4,6/5 sur 12 345 avis. Abonnement à 9 € par mois."
        fun withResearch(body: String) = DemandReplyGuard.check(DemandReplyGuardInput(body, request, null, research)).map { it.toString() }
        assertEquals(emptyList(), withResearch("Resa Sport est notée 4,6 sur 12 345 avis. Un échange ?"))
        assertEquals(
            listOf("[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « 9 € »"),
            withResearch("Nous le ferions pour 9 €. Un échange ?"),
        )
    }

    @Test
    fun `une phrase qui critique une application nommée est bloquée, la nommer sans la juger passe`() {
        val apps = listOf("« EVERSPORTS Réserver sport » (Eversport GmbH) : 4,2/5 sur 61 avis", "« Padel Now: Calendrier, Tournoi » (PADEL NOW) : pas encore noté")
        fun withApps(body: String) = DemandReplyGuard.check(DemandReplyGuardInput(body, request, null, apps.joinToString("\n"), apps)).map { it.toString() }
        val blocked = listOf("[BLOCK] application-nommée : ne rien dire contre « EVERSPORTS Réserver sport », seulement ce que sa fiche dit")
        // By the name of the app or by the name of its publisher, whatever the case
        assertEquals(blocked, withApps("Nous priorisons la synchronisation, contrairement à Eversport qui reste très générique. Un échange ?"))
        assertEquals(blocked, withApps("Les solutions comme EVERSPORTS imposent des flux standardisés. Un échange ?"))
        assertEquals(blocked, withApps("Eversports ne permet pas de gérer vos règles. Un échange ?"))
        assertEquals(emptyList(), withApps("Eversports permet déjà de réserver un cours dans une salle. Votre réseau a ses propres règles d'annulation. Un échange ?"))
        // A critical word in another sentence, or about nothing named, is not about the app
        assertEquals(emptyList(), withApps("Eversports existe déjà. Un outil générique ne connaît pas votre planning. Un échange ?"))
        assertEquals(listOf("EVERSPORTS Réserver sport"), NamedApps.named("Comme Eversport, vous voulez la réservation.", apps))
        assertEquals(emptyList(), NamedApps.named("Une application de padel serait hors sujet, maintenant comme demain.", apps))
    }

    @Test
    fun `la recherche ne source que des nombres entiers, pas leurs morceaux`() {
        val research = "« Resa Sport » (Resa SAS) : 4,6/5 sur 12 345 avis"
        fun withResearch(body: String) = DemandReplyGuard.check(DemandReplyGuardInput(body, request, null, research)).map { it.toString() }
        assertEquals(
            listOf("[BLOCK] chiffre-non-sourcé : « 345 » n'apparaît ni dans la demande ni dans la preuve de la référence"),
            withResearch("Nous visons 345 adhérents actifs. Un échange ?"),
        )
        assertEquals(
            listOf("[BLOCK] chiffre-non-sourcé : « 45 » n'apparaît ni dans la demande ni dans la preuve de la référence"),
            withResearch("Un gain de 45 % sur les appels. Un échange ?"),
        )
    }

    @Test
    fun `un de nos clients trouvé par la recherche reste bloqué s'il n'est pas la référence déclarée`() {
        val research = "« Decathlon Coach » (Decathlon) : 4,6/5 sur 12 345 avis"
        val v = DemandReplyGuard.check(DemandReplyGuardInput("Comme Decathlon Coach, votre app doit rester simple. Un échange ?", "Une app de sport.", null, research))
        assertEquals(listOf("[BLOCK] référence : Decathlon est cité sans être déclaré comme référence"), v.map { it.toString() })
    }

    @Test
    fun `un prix écrit avec une espace insécable est lu comme un seul nombre`() {
        val band = "Application mobile. Budget : 1 000 € à 10 000 €."
        listOf("\u202F", "\u00A0").forEach { space ->
            assertEquals(
                listOf(
                    "[BLOCK] chiffre-non-sourcé : « 3000 » n'apparaît ni dans la demande ni dans la preuve de la référence",
                    "[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « 3 000 € »",
                ),
                check("Un forfait de 3${space}000 €. Un échange ?", text = band),
            )
        }
        assertEquals(emptyList(), check("Votre budget de 10\u202F000 € cadre le périmètre. Un échange ?", text = band))
    }

    @Test
    fun `un prix qui n'est qu'un morceau d'un nombre de la demande est bloqué`() {
        assertEquals(
            listOf("[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « 500 € »"),
            check("Nous le faisons pour 500 €. Un échange ?", text = "Application mobile, budget de 1 500 € au plus."),
        )
        assertEquals(
            listOf("[BLOCK] engagement-chiffré : prix ou délai chiffré interdit : « 3 semaines »"),
            check("Livré en 3 semaines. Un échange ?", text = "Application de 3 écrans, mise en ligne le 3 mars."),
        )
    }

    @Test
    fun `les délais abrégés et les prix en toutes lettres sont bloqués`() {
        fun commitment(body: String) = check("$body Un échange ?").single().substringAfter("interdit : ")
        assertEquals("« 3j »", commitment("Une maquette en 3j."))
        assertEquals("« 2 sem. »", commitment("Une maquette en 2 sem. au plus."))
        assertEquals("« 20 h »", commitment("Un audit de 20 h."))
        assertEquals("« 3 k€ »", commitment("Un forfait de 3 k€."))
        assertEquals("« mille euros »", commitment("Un audit pour mille euros."))
        assertEquals("« en une semaine »", commitment("Une première version en une semaine."))
        assertEquals("« sous un mois »", commitment("Livraison sous un mois."))
    }

    @Test
    fun `un article devant une durée, un âge ou un mot qui commence comme une unité ne sont pas des engagements`() {
        assertEquals(emptyList(), check("Nous proposons un échange d'une heure, puis une semaine de recul pour vous. Cela vous va ?"))
        assertEquals(emptyList(), check("Plus de 10 ans de métier, 2 moissons de retours, 3 journées types observées. Cela vous va ?"))
    }

    @Test
    fun `un lien sans protocole, notre domaine sous une autre extension, un téléphone ou une messagerie sont des coordonnées`() {
        val detail = "[BLOCK] coordonnées : ni lien, ni email, ni téléphone : l'échange reste sur la plateforme"
        assertEquals(listOf(detail), check("Mon profil : linkedin.com/in/renaud. Un échange ?"))
        assertEquals(listOf(detail), check("Prenez un créneau sur calendly.com/doppio. Un échange ?"))
        assertEquals(listOf(detail), check("Voir doppio-lab.fr pour nos projets. Un échange ?"))
        assertEquals(listOf(detail), check("Écrivez-nous sur WhatsApp. Un échange ?"))
        assertTrue(detail in check("Appelez le +33 (0)6 12 34 56 78. Un échange ?"))
        assertTrue(detail in check("Appelez le 0033 6 12 34 56 78. Un échange ?"))
        assertTrue(detail in check("Appelez le 06\u00A012\u00A034\u00A056\u00A078. Un échange ?"))
        // A technology written with a dot is not a link
        assertEquals(emptyList(), check("Votre back-end en ASP.NET et Node.js reste en place. Un échange ?"))
    }

    @Test
    fun `un client cité sans être la référence déclarée est bloqué, Routine et Proton alertent seulement`() {
        assertEquals(
            listOf("[BLOCK] référence : Netatmo est cité sans être déclaré comme référence"),
            check("Comme pour Netatmo. Un échange ?"),
        )
        val v = DemandReplyGuard.check(DemandReplyGuardInput("Votre routine du matin. Un échange ?", request, null))
        assertEquals(listOf("[WARN] référence : Routine est cité sans être déclaré comme référence"), v.map { it.toString() })
        assertTrue(MessageGuard.isPublishable(v))
    }

    @Test
    fun `un client que la demande cite elle-même alerte sans bloquer`() {
        val v = DemandReplyGuard.check(DemandReplyGuardInput("Votre lien avec Decathlon compte. Un échange ?", request, null))
        assertEquals(listOf("[WARN] référence : Decathlon est cité sans être déclaré comme référence"), v.map { it.toString() })
        assertEquals(Severity.WARN, v.single().severity)
    }

    @Test
    fun `une référence inconnue ou sans étude de cas publique est bloquée`() {
        assertEquals(listOf("[BLOCK] référence : référence inconnue : nope"), check(sober, ref = "nope"))
        assertEquals(
            listOf("[BLOCK] référence : Happn n'a pas d'étude de cas publique, ne pas le citer"),
            check(sober, ref = "happn"),
        )
    }

    @Test
    fun `une réponse vide est bloquée`() {
        for (empty in listOf("", " \n ", "\t")) {
            assertEquals(listOf("[BLOCK] message-vide : le message est vide"), check(empty).filter { it.startsWith("[BLOCK]") }, "« $empty »")
        }
    }

    @Test
    fun `une réponse sans question ou avec trop de questions alerte`() {
        assertEquals(listOf("[WARN] appel-à-l'action : aucune question : terminer par une demande simple"), check("Bonjour."))
        assertEquals(listOf("[WARN] appel-à-l'action : trop de questions, en garder une"), check("Oui ? Non ? Alors ?"))
    }

    @Test
    fun `les limites des réponses gardent leurs valeurs`() {
        assertEquals(220, DemandReplyLimits.REPLY_MAX_WORDS)
        assertEquals(80, DemandReplyLimits.MIN_REQUEST_CHARS)
        assertEquals(6_000, DemandReplyLimits.MAX_REQUEST_CHARS)
        assertEquals(setOf("10"), DemandReplyLimits.STUDIO_NUMBERS)
        assertEquals(3, DemandReplyLimits.MAX_AUTO_ATTEMPTS)
        assertEquals(60L, DemandReplyLimits.BACKOFF_BASE_MINUTES)
        assertEquals(5, DemandReplyLimits.DEFAULT_PER_TICK)
        assertEquals(20, DemandReplyLimits.PAGE_READS_PER_TICK)
        assertEquals(2, DemandReplyLimits.MAX_APP_QUERIES)
        assertEquals(2, DemandReplyLimits.MAX_WEB_QUERIES)
        assertEquals(60, DemandReplyLimits.QUERY_CHARS)
        assertEquals(3, DemandReplyLimits.RESULTS_PER_QUERY)
        assertEquals(5, DemandReplyLimits.FINDINGS_PER_KIND)
        assertEquals(2, DemandReplyLimits.MAX_CITED_PAGES)
        assertEquals(200, DemandReplyLimits.ERROR_CHARS)
    }
}
