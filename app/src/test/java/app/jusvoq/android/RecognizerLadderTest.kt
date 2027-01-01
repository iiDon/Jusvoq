package app.jusvoq.android

import android.speech.SpeechRecognizer
import app.jusvoq.android.RecognizerLadder.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun withoutInternetTheSameRecognizerWaits() {
        for (error in listOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT)) {
            val only = RecognizerLadder(1)
            assertEquals(listOf(Next.Again(800), Next.Offline(2_000), Next.Offline(4_000), Next.Offline(8_000), Next.Offline(16_000), Next.Offline(30_000), Next.Offline(30_000)),
                List(7) { only.after(error) })
            only.reset()
            assertEquals("it understood something", Next.Again(800), only.after(error))
            val two = RecognizerLadder(2)
            assertEquals("a broken service is left in the end", Next.Switch, List(6) { two.after(error) }.last())
            assertEquals(1, two.step)
            assertTrue("and the last one never gives up", List(50) { two.after(error) }.none { it == Next.GiveUp })
        }
    }

    /** Seen on a phone: Google names the network once, and then says that it has no Arabic. */
    @Test fun aLanguageThatIsGoneWithTheInternetComesBackWithIt() {
        val gone = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
        val worked = RecognizerLadder(3)
        assertEquals("no Arabic on the phone itself", Next.Switch, worked.after(gone))
        worked.works()
        assertEquals(Next.Again(800), worked.after(SpeechRecognizer.ERROR_NETWORK))
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L).map { Next.Offline(it) }, List(7) { worked.after(gone) })
        assertEquals("it worked before, so it is not left", 1, worked.step)
        worked.works()
        assertEquals("even without naming the network", Next.Again(800), worked.after(gone))

        val never = RecognizerLadder(3)
        never.after(gone)
        never.after(SpeechRecognizer.ERROR_NETWORK)
        val steps = List(30) { assertTrue(never.after(gone) != Next.GiveUp); never.step }
        assertEquals("the others are tried in turn", setOf(1, 2), steps.toSet())
    }

    @Test fun aPhoneWithoutAnyRecognizerGivesUp() {
        val ladder = RecognizerLadder(0)
        repeat(2) { ladder.after(RecognizerLadder.NOT_STARTED) }
        assertEquals(Next.GiveUp, ladder.after(RecognizerLadder.NOT_STARTED))
    }
}
