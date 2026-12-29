package app.jusvoq.android

import android.speech.SpeechRecognizer
import org.junit.Assert.*
import org.junit.Test

class OwnSoundTest {
    private val ignoring = mutableSetOf<String>()
    private val sound = OwnSound(ignoring)
    private fun ended(taken: Boolean?, voiced: Boolean = true) = VoiceGate.Ended(taken, voiced)

    @Test fun aServiceThatReadsIsKeptAndOnlyTestedOnce() {
        assertTrue(sound.untested("a"))
        assertFalse(sound.ended("a", ended(true, voiced = false), words = false, SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(sound.untested("a"))
        assertTrue(sound.usable("a"))
        assertTrue("Each service is tested on its own", sound.untested("b"))
    }

    @Test fun aServiceThatIgnoresOurSoundGoesBackToItsMicrophoneAlsoInTheNextSession() {
        assertFalse("Its result still counts", sound.ended("a", ended(false), words = true, error = null))
        assertFalse(sound.usable("a"))
        assertFalse(OwnSound(ignoring).usable("a"))
        assertTrue(OwnSound(ignoring).usable("b"))
    }

    @Test fun anErrorOurSoundMayHaveCausedIsRepeatedOnceWithoutIt() {
        for (error in listOf(SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_AUDIO, RecognizerLadder.NOT_STARTED)) {
            val sound = OwnSound(mutableSetOf())
            assertTrue(sound.ended("a", ended(null), words = false, error))
            assertFalse(sound.usable("a"))
            assertFalse(sound.ended("a", ended(null), words = false, error))
        }
    }

    @Test fun languageAndNetworkErrorsStayWithTheRecognizerLadder() {
        for (error in listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
            assertFalse(sound.ended("a", ended(false), words = false, error))
            assertTrue(sound.usable("a"))
        }
    }

    @Test fun aServiceThatNeverUnderstandsOurSoundIsGivenItsMicrophoneButNoiseAfterWordsIsFine() {
        val noise = SpeechRecognizer.ERROR_NO_MATCH
        repeat(4) { sound.ended("a", ended(true), words = false, noise) }
        assertTrue(sound.usable("a"))
        sound.ended("a", ended(true), words = false, noise)
        assertFalse(sound.usable("a"))

        val good = OwnSound(mutableSetOf())
        good.ended("a", ended(true), words = true, error = null)
        repeat(20) { good.ended("a", ended(true), words = false, noise) }
        assertTrue(good.usable("a"))
        assertFalse("Later errors count as usual", good.ended("a", ended(true), words = false, SpeechRecognizer.ERROR_CLIENT))
        good.hung("a")
        assertTrue(good.usable("a"))
    }
}
