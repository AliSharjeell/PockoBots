package dev.pocket.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the voice, without a phone. */
class VoicePlanTest {
    @Test
    fun aReplyIsCutByScript() {
        val pieces = VoicePlan.segment("صباح الخير، سيدي. Your build is ready.")
        assertEquals(2, pieces.size)
        assertEquals(VoicePlan.ARABIC, pieces[0].language)
        assertTrue(pieces[0].text.contains("صباح"))
        assertEquals(VoicePlan.ENGLISH, pieces[1].language)
        assertTrue(pieces[1].text.contains("Your build is ready"))
    }

    @Test
    fun anEmptyReplyHasNothingToSpeak() {
        assertEquals(0, VoicePlan.segment("   ").size)
        assertEquals(0, VoicePlan.segment("").size)
    }

    @Test
    fun frenchIsRecognisedAmongLatinText() {
        val pieces = VoicePlan.segment("Bonjour, le fichier est prêt pour vous.")
        assertEquals(1, pieces.size)
        assertEquals(VoicePlan.FRENCH, pieces[0].language)
        val english = VoicePlan.segment("The file is ready for you sir.")
        assertEquals(VoicePlan.ENGLISH, english[0].language)
    }

    @Test
    fun numbersStayInTheirPiece() {
        val pieces = VoicePlan.segment("The build failed in 3 steps.")
        assertEquals(1, pieces.size)
        assertTrue(pieces[0].text.contains("3"))
    }

    @Test
    fun aLocalVoiceComesFirstAndTheBestQualityWins() {
        val choices = listOf(
            VoicePlan.Choice("network-ar", VoicePlan.ARABIC, local = false, quality = 500),
            VoicePlan.Choice("ar-b", VoicePlan.ARABIC, local = true, quality = 300),
            VoicePlan.Choice("ar-a", VoicePlan.ARABIC, local = true, quality = 400)
        )
        assertEquals("ar-a", VoicePlan.bestVoice(choices, VoicePlan.ARABIC)?.name)
        // A language with no local voice still speaks with the best voice there is.
        assertEquals("fr-net", VoicePlan.bestVoice(listOf(VoicePlan.Choice("fr-net", VoicePlan.FRENCH, false, 100)), VoicePlan.FRENCH)?.name)
        assertNull(VoicePlan.bestVoice(choices, VoicePlan.FRENCH))
    }

    @Test
    fun aLanguageChoiceOverridesTheScript() {
        val pieces = VoicePlan.withLanguage(VoicePlan.segment("Hello سيدي"), VoicePlan.ARABIC)
        assertTrue(pieces.all { it.language == VoicePlan.ARABIC })
        assertEquals(2, VoicePlan.withLanguage(VoicePlan.segment("Hello سيدي"), VoicePlan.AUTOMATIC).size)
    }

    @Test
    fun theRateStaysInsideWhatTheEngineAccepts() {
        assertEquals(0.5f, VoicePlan.speechRate(0.1f))
        assertEquals(2.0f, VoicePlan.speechRate(9f))
        assertEquals(1.0f, VoicePlan.speechRate(1f))
    }

    @Test
    fun theRecognizerHearsArabicOrEnglish() {
        assertEquals(VoicePlan.ARABIC, VoicePlan.recognizerLanguage("ar-DZ"))
        assertEquals(VoicePlan.ENGLISH, VoicePlan.recognizerLanguage("fr-FR"))
        assertEquals(VoicePlan.ENGLISH, VoicePlan.recognizerLanguage("en-US"))
    }
}
