package app.jusvoq.android

import android.speech.SpeechRecognizer
import app.jusvoq.android.RecognizerLadder.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** Seen on a phone that started without internet: every service says that it has no Arabic. */
    @Test fun aSessionThatStartsWithoutInternetWaitsForIt() {
        val gone = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
        val ladder = RecognizerLadder(4, online = 1)
        assertEquals(listOf(Next.Switch, Next.Switch, Next.Switch, Next.GiveUp), List(4) { ladder.after(gone) })
        assertTrue(ladder.maybeOffline(gone))
        assertFalse(ladder.maybeOffline(SpeechRecognizer.ERROR_CLIENT))
        assertEquals(Next.Offline(2_000), ladder.lost())
        assertEquals("not the one that works offline", 1, ladder.step)
        assertTrue(ladder.guessed)
        assertEquals(listOf(4_000L, 8_000L, 16_000L).map { Next.Offline(it) }, List(3) { ladder.after(gone) })
        assertTrue(List(40) { ladder.after(gone) }.none { it == Next.GiveUp })

        ladder.found()
        assertFalse(ladder.guessed)
        assertEquals(1, ladder.step)
        ladder.works()
        assertEquals("a later loss is an ordinary one", Next.Again(800), ladder.after(gone))
    }

    /** Seen on a device: the last recognizer of the phone was broken, and listening ended although the internet came back. */
    @Test fun aBrokenRecognizerDoesNotEndTheWaitForTheInternet() {
        val gone = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
        val broken = SpeechRecognizer.ERROR_SERVER_DISCONNECTED
        val ladder = RecognizerLadder(3, online = 1)
        ladder.after(gone)
        ladder.after(SpeechRecognizer.ERROR_NETWORK)
        repeat(3) {
            while (ladder.after(gone) != Next.Switch) Unit
            assertEquals(2, ladder.step)
            assertEquals(listOf(Next.Again(800), Next.Again(1600), Next.Offline(4_000)), List(3) { ladder.after(broken) })
            assertEquals("back to the one that needs the internet", 1, ladder.step)
        }
        ladder.works()
        assertEquals("with internet a broken one still ends it", listOf(Next.Again(800), Next.Again(1600), Next.Switch, Next.Again(800), Next.Again(1600), Next.GiveUp), List(6) { ladder.after(broken) })
    }

    @Test fun aLanguageThatIsReallyMissingStillEndsSpeechInput() {
        val gone = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
        val ladder = RecognizerLadder(3, online = 1)
        while (ladder.after(gone) != Next.GiveUp) Unit
        ladder.lost()
        ladder.after(gone)
        ladder.found() // the internet is back, and nothing changed
        assertEquals(listOf(Next.Switch, Next.GiveUp), List(2) { ladder.after(gone) })
    }

    @Test fun onlyAnAddressOfItsOwnNetworkCounts() {
        fun at(vararg addresses: String) = addresses.map { java.net.InetAddress.getByName(it) }
        assertFalse(Internet.attached(at("127.0.0.1", "::1", "fe80::1", "169.254.3.4")))
        assertFalse(Internet.attached(emptyList()))
        for (own in listOf("192.168.1.20", "10.0.2.16", "2001:db8::5")) assertTrue(own, Internet.attached(at("127.0.0.1", own)))
    }

    @Test fun aPhoneWithoutAnyRecognizerGivesUp() {
        val ladder = RecognizerLadder(0)
        repeat(2) { ladder.after(RecognizerLadder.NOT_STARTED) }
        assertEquals(Next.GiveUp, ladder.after(RecognizerLadder.NOT_STARTED))
    }
}
