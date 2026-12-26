package lab.doppio.bloom.core.usecase

import lab.doppio.bloom.core.discovery.HiringRules
import lab.doppio.bloom.core.model.Account
import lab.doppio.bloom.core.model.Fact
import lab.doppio.bloom.core.model.FactKind
import lab.doppio.bloom.core.model.Sector
import lab.doppio.bloom.core.model.Signal
import lab.doppio.bloom.core.model.SignalType
import lab.doppio.bloom.core.scoring.ScoreReasons
import lab.doppio.bloom.core.scoring.Scoring
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadableReasonsTest {
    private fun read(stored: String) = ReadableReasons.read(stored).let { it.part to it.text }

    @Test
    fun `un signal enregistré avec son code se lit avec son libellé`() {
        assertEquals(ScorePart.SIGNALS to "+22 recrutement bloqué", read("+22 signal hiring_stuck"))
        assertEquals(ScorePart.SIGNALS to "+20 plaintes qualité (avis)", read("+20 signal quality_complaints"))
        assertEquals(ScorePart.SIGNALS to "+30 recommandation", read("+30 signal referral"))
        assertEquals(ScorePart.SIGNALS to "+6 équipe LLM", read("+6 signal ai_adoption"))
    }

    @Test
    fun `chaque type de signal a un libellé lisible`() {
        SignalType.entries.forEach { type ->
            val (part, text) = read(ScoreReasons.signal(5, type))
            assertEquals(ScorePart.SIGNALS, part, type.name)
            assertEquals(OverviewLabels.signal(type).lowercase(), text.removePrefix("+5 ").lowercase(), type.name)
        }
    }

    @Test
    fun `un code de signal disparu reste dans les signaux, tel quel`() {
        assertEquals(ScorePart.SIGNALS to "+9 signal old_code", read("+9 signal old_code"))
    }

    @Test
    fun `le plafond va avec les signaux`() {
        assertEquals(ScorePart.SIGNALS to "Signaux plafonnés à 50 (67 avant plafond)", read("Signaux plafonnés à 50 (67 avant plafond)"))
    }

    @Test
    fun `le lien existant garde ce que vous avez écrit, même si cela ressemble à un signal`() {
        assertEquals(ScorePart.LINK to "+10 lien existant : ancien client", read("+10 lien chaud : ancien client"))
        assertEquals(ScorePart.LINK to "+10 lien existant : a dit +5 signal funding", read("+10 lien chaud : a dit +5 signal funding"))
        assertEquals(ScorePart.LINK to "+10 lien existant : ancien client\nvu en 2025", read("+10 lien chaud : ancien client\nvu en 2025"))
    }

    @Test
    fun `une raison de cible perd la référence interne du fait`() {
        assertEquals(ScorePart.TARGET to "+12 app mobile en production", read("+12 app mobile en production"))
        assertEquals(
            ScorePart.TARGET to "-20 stack cross-platform (Flutter ou React Native) : Doppio fait du natif et du KMP",
            read(ScoreReasons.crossPlatform(20, "a1b2c3")),
        )
    }

    @Test
    fun `les points lus dans chaque partie d'un vrai score donnent le total de la partie`() {
        val now = Instant.parse("2026-10-12T08:00:00Z")
        val account = Account(name = "X", iosAppId = 1, headcount = 100, sector = Sector.RETAIL, warmPath = "ancien client")
        val signals = listOf(SignalType.QUALITY_COMPLAINTS, SignalType.FUNDING).map { Signal(0, it, 1.0, now.toString(), emptyList()) }
        val flutter = Fact("f1", 0, FactKind.JOB_POSTING, HiringRules.crossPlatformStatement("Développeur mobile"), "https://x.test", now.toString())
        val s = Scoring.score(account, signals, now, listOf(flutter))
        val points = s.reasons.map(ReadableReasons::read).groupBy({ it.part }, { it.text.substringBefore(' ').toInt() }).mapValues { it.value.sum() }
        assertTrue(s.reasons.any { "[F:" in it }, "the penalty is part of this score: ${s.reasons}")
        assertEquals(mapOf(ScorePart.TARGET to s.fit, ScorePart.SIGNALS to s.intent, ScorePart.LINK to s.warm), points)
    }
}
