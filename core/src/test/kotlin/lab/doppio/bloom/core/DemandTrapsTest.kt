package lab.doppio.bloom.core

import lab.doppio.bloom.core.guard.DemandTraps
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the code itself spots in a request, whatever the model says. */
class DemandTrapsTest {
    @Test
    fun `une demande qui impose Flutter, React Native ou FlutterFlow est signalée`() {
        assertEquals(
            listOf("La demande cite Flutter, que Doppio ne pratique pas"),
            DemandTraps.detect("Application Android et iOS en Flutter / Dart, avec Riverpod."),
        )
        assertEquals(
            listOf("La demande cite React Native, que Doppio ne pratique pas"),
            DemandTraps.detect("Stack imposée : React / React-Native et Node.js."),
        )
        assertEquals(
            listOf("La demande cite un outil no-code, que Doppio ne pratique pas"),
            DemandTraps.detect("Je cherche un expert FlutterFlow pour mon application."),
        )
        assertEquals(
            listOf("La demande cite un outil no-code, que Doppio ne pratique pas"),
            DemandTraps.detect("Réalisation en no code (Bubble) ou en code."),
        )
    }

    @Test
    fun `une demande réservée aux freelances est signalée`() {
        val expected = listOf("La demande dit chercher un freelance, Doppio est un studio")
        assertEquals(expected, DemandTraps.detect("Nous recherchons un développeur freelance pour une appli iPhone."))
        assertEquals(expected, DemandTraps.detect("Projet sérieux, pas d'agence merci."))
    }

    @Test
    fun `une demande qui refuse les réponses générées par IA est signalée`() {
        assertEquals(
            listOf("La demande parle de réponses générées par IA, à relire avant de coller"),
            DemandTraps.detect("MERCI DE NE PAS M'ENVOYER DE RÉPONSES GÉNÉRÉES PAR CHATGPT, JE LES IGNORE."),
        )
    }

    @Test
    fun `refuser l'IA pour répondre ou le copier-coller est signalé aussi`() {
        val expected = listOf("La demande parle de réponses générées par IA, à relire avant de coller")
        assertEquals(expected, DemandTraps.detect("Merci de ne pas utiliser l'IA pour répondre à cette annonce."))
        assertEquals(expected, DemandTraps.detect("Les copier-coller ne seront pas lus."))
        assertEquals(expected, DemandTraps.detect("Toute proposition rédigée par une IA sera ignorée."))
    }

    @Test
    fun `une application qui utilise l'IA n'est pas une demande qui refuse les réponses par IA`() {
        assertEquals(emptyList(), DemandTraps.detect("Application de messagerie avec une IA intégrée qui propose des réponses automatiques aux clients."))
        assertEquals(emptyList(), DemandTraps.detect("Offre de service pour un chatbot IA sur notre site."))
        assertEquals(emptyList(), DemandTraps.detect("Les messages des utilisateurs sont résumés par ChatGPT dans l'application."))
    }

    @Test
    fun `une demande sans piège ne signale rien`() {
        assertEquals(emptyList(), DemandTraps.detect("Application de réservation pour un réseau de salles de sport, iOS et Android."))
    }
}
