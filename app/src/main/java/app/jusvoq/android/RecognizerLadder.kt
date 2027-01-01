package app.jusvoq.android

import android.annotation.SuppressLint
import android.speech.SpeechRecognizer

/**
 * Which of the phone's speech recognizers to use. The first one works offline, but it may not know the language, and
 * then only another one can help. Never goes back up: a recognizer that failed for good would fail again.
 */
internal class RecognizerLadder(private val steps: Int) {
    sealed interface Next {
        /** Try the same recognizer again after [delay] ms. */
        data class Again(val delay: Long) : Next
        /** Retire this recognizer and start the one at [step]. */
        data object Switch : Next
        data object GiveUp : Next
        /** It needs the internet and does not get it. Keep this recognizer, tell the user, and look again after [delay] ms. */
        data class Offline(val delay: Long) : Next
    }

    var step = 0
        private set
    private var failures = 0
    private var offline = 0

    /** The recognizer understood something, or the user asked for a new try. */
    fun reset() { failures = 0; offline = 0 }

    fun after(error: Int): Next {
        // Silence and noise are normal. The recognizer itself works.
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            reset()
            return Next.Again(400)
        }
        if (error in NETWORK) {
            // A service that says so for a long time may also be broken, and then another one can help.
            if (++offline == 1) return Next.Again(800)
            if (offline < 6 || step + 1 >= steps) return Next.Offline(minOf(2_000L shl minOf(offline - 2, 4), 30_000L))
            step++
            reset()
            return Next.Switch
        }
        failures++
        if (error !in LANGUAGE && failures < 3) return Next.Again(400L shl failures)
        if (step + 1 >= steps) return Next.GiveUp
        step++
        reset()
        return Next.Switch
    }

    companion object {
        /** No recognizer could be created, or it refused to start. */
        const val NOT_STARTED = -1

        private val NETWORK = setOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT)

        /** The language is unknown to this recognizer, or its offline data is missing. Repeating cannot change that. */
        @SuppressLint("InlinedApi") // Plain numbers. Older versions of Android never send them.
        private val LANGUAGE = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
    }
}
