package app.jusvoq.android

import android.speech.SpeechRecognizer
import app.jusvoq.android.RecognizerLadder.Next
import org.junit.Assert.assertEquals
import org.junit.Test

class RecognizerLadderTest {
    @Test fun aMissingLanguageMovesOnAtOnceInsteadOfEndingSpeechInput() {
        for (error in listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
            val ladder = RecognizerLadder(3)
            assertEquals(Next.Switch, ladder.after(error))
            assertEquals(1, ladder.step)
            assertEquals(Next.Switch, ladder.after(error))
            assertEquals(2, ladder.step)
            assertEquals(Next.GiveUp, ladder.after(error))
            assertEquals("Stays on the last one", 2, ladder.step)
        }
    }

    @Test fun otherErrorsAreRepeatedTwiceBeforeTheNextRecognizer() {
        val ladder = RecognizerLadder(2)
        val error = SpeechRecognizer.ERROR_CLIENT
        assertEquals(listOf(Next.Again(800), Next.Again(1600), Next.Switch), List(3) { ladder.after(error) })
        assertEquals(listOf(Next.Again(800), Next.Again(1600), Next.GiveUp), List(3) { ladder.after(error) })
        ladder.reset()
        assertEquals("A new try is possible", Next.Again(800), ladder.after(error))
    }

    @Test fun silenceNeverLeavesAWorkingRecognizer() {
        val ladder = RecognizerLadder(3)
        repeat(20) {
            assertEquals(Next.Again(400), ladder.after(SpeechRecognizer.ERROR_NO_MATCH))
            assertEquals(Next.Again(400), ladder.after(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        }
        ladder.after(SpeechRecognizer.ERROR_NETWORK)
        ladder.after(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals("Silence proves it still runs", Next.Again(800), ladder.after(SpeechRecognizer.ERROR_NETWORK))
        assertEquals(0, ladder.step)
    }

    @Test fun aPhoneWithoutAnyRecognizerGivesUp() {
        val ladder = RecognizerLadder(0)
        repeat(2) { ladder.after(RecognizerLadder.NOT_STARTED) }
        assertEquals(Next.GiveUp, ladder.after(RecognizerLadder.NOT_STARTED))
    }
}
