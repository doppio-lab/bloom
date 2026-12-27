package lab.doppio.bloom.agents

import kotlinx.coroutines.test.runTest
import lab.doppio.bloom.core.model.ReplyIntent
import lab.doppio.bloom.core.port.AgentRunRepository
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplyClassifierAgentTest {
    private val runRepo = FakeAgentRunRepository()

    private fun classifier(executor: CannedExecutor) = ReplyClassifierAgent(fakeLlm(executor), testTracker(runRepo), fixedClock)

    private fun answer(intent: String, confidence: Double = 0.9, followUpOn: String = "", referral: String = "", suggestedReply: String = "") =
        """{"intent":"$intent","confidence":$confidence,"followUpOn":"$followUpOn","referral":"$referral","summary":"Résumé","suggestedReply":"$suggestedReply"}"""

    @Test
    fun `the structured answer becomes a classification`() = runTest {
        val executor = CannedExecutor(answer("meeting_request", 0.8, followUpOn = "2026-12-01", suggestedReply = "Jeudi 10h ?"))
        val result = classifier(executor).classify("Re: Crash au paiement", "Oui, appelez-moi jeudi.", accountId = 5)

        assertEquals(ReplyIntent.MEETING_REQUEST, result.intent)
        assertEquals(0.8, result.confidence)
        assertEquals(LocalDate.parse("2026-12-01"), result.followUpOn)
        assertNull(result.referral)
        assertEquals("Résumé", result.summary)
        assertEquals("Jeudi 10h ?", result.suggestedReply)
        assertEquals(1, executor.calls)
        // The model is told today's date from the injected clock
        assertTrue("Date du jour : 2026-11-06" in executor.systemText(0))
        assertEquals(listOf("reply-classifier"), runRepo.runs.map { it.agent })
        assertEquals(10, runRepo.runs.single().inTok)
    }

    @Test
    fun `an unknown intent falls back to OTHER, confidence is clamped and a bad date is dropped`() = runTest {
        val executor = CannedExecutor(answer("maybe_later", confidence = 1.7, followUpOn = "bientôt", referral = "Jean Dupont, CTO"))
        val result = classifier(executor).classify(null, "Peut-être.", accountId = null)

        assertEquals(ReplyIntent.OTHER, result.intent)
        assertEquals(1.0, result.confidence)
        assertNull(result.followUpOn)
        assertEquals("Jean Dupont, CTO", result.referral)
        assertNull(result.suggestedReply)
    }

    @Test
    fun `an explicit opt-out is decided by code without calling the model`() = runTest {
        val executor = CannedExecutor(answer("INTERESTED"))
        val result = classifier(executor).classify("Re: x", "Merci de me désinscrire de vos envois.", accountId = 5)

        assertEquals(ReplyIntent.UNSUBSCRIBE, result.intent)
        assertEquals(1.0, result.confidence)
        assertEquals(0, executor.calls)
        assertTrue(runRepo.runs.isEmpty())
    }

    @Test
    fun `the quoted thread is not sent to the model`() = runTest {
        val executor = CannedExecutor(answer("NOT_NOW"))
        classifier(executor).classify("Re: x", "Pas maintenant.\nLe 3 nov., Renaud a écrit :\n> Bonjour, on peut auditer l'app", accountId = 5)
        val sent = executor.userText(0)
        assertTrue("Pas maintenant." in sent)
        assertFalse("auditer" in sent)
    }

    /** The day already used [before] tokens, and every run logged since adds its own, as the real table does. */
    private fun dayWith(before: Long) = object : AgentRunRepository by runRepo {
        override suspend fun tokensSince(since: Instant): Long = before + runRepo.runs.sumOf { it.inTok + it.outTok }
    }

    @Test
    fun `une réponse est classée même quand le budget du jour est épuisé, et les autres agents restent refusés`() = runTest {
        val executor = CannedExecutor(answer("INTERESTED"))
        val tracker = testTracker(dayWith(before = 1_000), dailyTokenBudget = 1_000)

        val result = ReplyClassifierAgent(fakeLlm(executor), tracker, fixedClock).classify("Re: x", "Oui, parlons-en.", accountId = 5)

        assertEquals(ReplyIntent.INTERESTED, result.intent)
        assertEquals(listOf(FakeAgentRunRepository.Run("reply-classifier", 5, testModel.value, 10, 5, success = true, error = null)), runRepo.runs)
        val refusal = assertFailsWith<TokenBudgetExceeded> { tracker.track("writer", 5, testModel) { "jamais écrit" } }
        assertTrue("(1015)" in refusal.message.orEmpty(), "the 15 tokens of the classifier count in the day: ${refusal.message}")
    }

    @Test
    fun `les tokens d'une réponse classée peuvent épuiser le budget des autres agents`() = runTest {
        val tracker = testTracker(dayWith(before = 990), dailyTokenBudget = 1_000)
        tracker.track("writer", 5, testModel) { "encore permis" }

        ReplyClassifierAgent(fakeLlm(CannedExecutor(answer("NOT_NOW"))), tracker, fixedClock).classify("Re: x", "Pas maintenant.", accountId = 5)

        assertFailsWith<TokenBudgetExceeded> { tracker.track("writer", 5, testModel) { "jamais écrit" } }
    }
}

class ReplyHelpersTest {
    @Test
    fun `trimQuoted cuts at the first quoted line or attribution`() {
        assertEquals("Oui.\nMerci", trimQuoted("Oui.\nMerci\n> citation\nsuite"))
        assertEquals("Oui.", trimQuoted("Oui.\nLe 3 nov., Renaud a écrit :\ntexte"))
        assertEquals("Yes.", trimQuoted("Yes.\nOn Mon, Renaud wrote:\ntext"))
    }

    @Test
    fun `the quoted email below an Outlook style header is cut before the hard-stop check`() {
        val body = "Oui, intéressé\n\nDe : Prénom <x@doppio-studio.fr>\nEnvoyé : lundi 13 octobre 2026 09:12\nObjet : app mobile\n\nTexte de notre email avec lien de désinscription"
        val trimmed = trimQuoted(body)
        assertEquals("Oui, intéressé", trimmed)
        assertFalse(isHardStop(trimmed))
    }

    @Test
    fun `every usual quoted-header style is cut`() {
        val reply = "Pas maintenant, revenez en janvier.\n\n"
        listOf(
            "From: x@doppio-studio.fr\nSent: Monday",
            "-----Original Message-----\nFrom: x",
            "-----Message d'origine-----\nDe : x",
            "Le lun. 13 oct. 2026, Prénom a écrit :\n> notre email",
            "On Mon, Oct 13, 2026, Prénom wrote:\n> our email",
            "> notre email cité",
            "--\nSignature\ndésinscription",
        ).forEach { quoted ->
            assertEquals("Pas maintenant, revenez en janvier.", trimQuoted(reply + quoted), "header: $quoted")
        }
    }

    @Test
    fun `the prospect's own words are kept`() {
        val body = "Bonjour,\nde notre côté on est plutôt satisfaits de l'app.\nMerci"
        assertEquals(body, trimQuoted(body))
    }

    @Test
    fun `the word stop inside an interested reply is not a hard stop`() {
        assertFalse(isHardStop("On travaille non-stop sur l'app, intéressé"))
        assertTrue(isHardStop("Je souhaite ne plus recevoir vos emails"))
        assertTrue(isHardStop("Merci de ne plus m'écrire"))
    }

    @Test
    fun `trimQuoted caps the length`() {
        assertEquals(4_000, trimQuoted("x".repeat(10_000)).length)
    }

    @Test
    fun `hard stops are caught in the first 400 characters only`() {
        listOf("Désinscrivez-moi", "Please unsubscribe me", "Ne plus me contacter svp", "retirez-moi de la liste", "remove me", "opt out", "Stop.").forEach {
            assertTrue(isHardStop(it), it)
        }
        assertFalse(isHardStop("Intéressé, rappelez-moi la semaine prochaine."))
        assertFalse(isHardStop("a".repeat(401) + " unsubscribe"))
    }

    @Test
    fun `« stop » n'est une opposition que s'il demande d'arrêter`() {
        listOf("Stop", "STOP !", "Bonjour,\nstop.\nMerci", "Please stop.", "Stop emailing me", "Stop aux mails").forEach { assertTrue(isHardStop(it), it) }
        listOf("Notre support est non-stop.", "Le service tourne non stop", "We are a one-stop shop", "Can you stop by on Monday?").forEach { assertFalse(isHardStop(it), it) }
    }

    @Test
    fun `trimQuoted coupe les citations d'Outlook, qui contiennent notre lien de désinscription`() {
        assertEquals("Avec plaisir.", trimQuoted("Avec plaisir.\n\n-----Message d'origine-----\nDe : Renaud").trim())
        assertEquals("Avec plaisir.", trimQuoted("Avec plaisir.\n\n________________________________\nDe : Renaud").trim())
        assertEquals("Avec plaisir.", trimQuoted("Avec plaisir.\n\nDe : Renaud <r@doppio.test>\nEnvoyé : lundi\nÀ : Jane\nObjet : x").trim())
        assertEquals("Sure.", trimQuoted("Sure.\n\nFrom: Renaud\nSent: Monday\nTo: Jane").trim())
        assertEquals("De : 9 h à 10 h, ça me va.\nMerci", trimQuoted("De : 9 h à 10 h, ça me va.\nMerci"))
    }
}
