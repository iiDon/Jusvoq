package app.jusvoq.android

import android.annotation.SuppressLint
import android.speech.SpeechRecognizer

/**
 * Which of the phone's speech recognizers to use. The first one works offline, but it may not know the language, and
 * then only another one can help. Never goes back up, except without internet: a recognizer that failed for good would fail again.
 */
internal class RecognizerLadder(private val steps: Int, /** The first one that may use the internet. */ private val online: Int = 0) {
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

    private var proven = -1 // the step that worked in this session
    private var cutAt = -1 // the step that lost the internet, until one works again

    /** No service named the internet, but there was none when every one of them said that it lacks the language. */
    var guessed = false
        private set

    /** The user asked for a new try. */
    fun reset() { failures = 0; offline = 0 }

    /** The recognizer works: it understood something, or heard that there was nothing to understand. */
    fun works() { reset(); proven = step; cutAt = -1; guessed = false }

    /** After [Next.GiveUp] because of the language, and without internet: wait for it like after a lost connection. */
    fun lost(): Next {
        guessed = true
        step = online
        cutAt = online
        offline = 2
        return Next.Offline(2_000)
    }

    /** The internet is there, so what the services say about the language is true now. Ask each of them once more. */
    fun found() {
        guessed = false
        step = online
        cutAt = -1
        reset()
    }

    /** True when another reason than the language is possible. */
    fun maybeOffline(error: Int) = error in LANGUAGE && steps > 0

    fun after(error: Int): Next {
        // Silence and noise are normal. The recognizer itself works.
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            works()
            return Next.Again(400)
        }
        // Google's service names the network only once. After that an Arabic request gets "language not supported", as it has no Arabic offline.
        if (error in NETWORK || error in LANGUAGE && (cutAt >= 0 || step == proven)) {
            if (cutAt < 0) cutAt = step
            if (++offline == 1) return Next.Again(800)
            // A service that says so for a long time may also be broken, and then another one can help. Not one that worked before.
            val other = if (step == proven) step else if (step + 1 < steps) step + 1 else cutAt
            if (offline < 6 || other == step) return Next.Offline(minOf(2_000L shl minOf(offline - 2, 4), 30_000L))
            step = other
            reset()
            return Next.Switch
        }
        failures++
        if (error !in LANGUAGE && failures < 3) return Next.Again(400L shl failures)
        if (step + 1 >= steps) {
            if (cutAt < 0 || cutAt == step) return Next.GiveUp
            // The other one was only tried because the internet stayed away, and it is no help. Go on waiting with the first.
            step = cutAt
            failures = 0
            offline = 2
            return Next.Offline(4_000)
        }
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
