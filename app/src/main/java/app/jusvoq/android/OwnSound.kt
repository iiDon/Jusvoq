package app.jusvoq.android

import android.annotation.SuppressLint
import android.speech.SpeechRecognizer

/**
 * Which recognizers can listen to our own microphone sound. Android lets a service ignore it without saying so, so each
 * one is watched, and one that cannot do it goes back to using the microphone itself.
 * [ignoring] holds the names of services that were seen to ignore it. It outlives one session.
 */
internal class OwnSound(private val ignoring: MutableSet<String>) {
    private enum class State { READS, WORKS, REFUSED }

    private val states = mutableMapOf<String, State>()
    private var wordless = 0
    private var unread = 0
    private var broken = 0

    fun usable(name: String) = name !in ignoring && states[name] != State.REFUSED

    /** Not known yet. Start it before anyone speaks, so finding out does not cost the user's first words. */
    fun untested(name: String) = usable(name) && name !in states

    /** It was seen to read our sound. */
    fun proven(name: String) = usable(name) && name in states

    fun ignores(name: String) { ignoring += name }

    /** It never answered. A recognizer that understood something before gets another chance. */
    fun hung(name: String) { if (states[name] != State.WORKS) states[name] = State.REFUSED }

    /**
     * A cycle on our sound is over, with an [error] or a result. True when the sound itself is likely the problem:
     * then the same recognizer must be tried with its own microphone, and the error does not count against it.
     * One error proves nothing, and the next cycle gets the same sentence again. Twice without reading any of our sound, or three
     * times at all, does. Trouble with the network or the server never does.
     */
    fun ended(name: String, sound: VoiceGate.Ended, words: Boolean, error: Int?): Boolean {
        if (!usable(name) || states[name] == State.WORKS || error in LANGUAGE) return false
        if (error != null && error !in SILENCE) {
            if (error in PASSING) return false
            broken++
            if (sound.taken != true) unread++
            if (unread < 2 && broken < 3) return false
            states[name] = State.REFUSED
            return true
        }
        unread = 0
        broken = 0
        when {
            sound.taken == null -> Unit
            !sound.taken -> ignores(name)
            words -> states[name] = State.WORKS
            else -> {
                states[name] = State.READS
                // It reads, but may not understand this kind of sound. Noise also looks like this, so be patient.
                if (sound.voiced && ++wordless >= 5) states[name] = State.REFUSED
            }
        }
        return false
    }

    @SuppressLint("InlinedApi") // Plain numbers. Older versions of Android never send them.
    private companion object {
        val SILENCE = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        val LANGUAGE = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        /** Trouble that has nothing to do with where the sound comes from. */
        val PASSING = setOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
    }
}
