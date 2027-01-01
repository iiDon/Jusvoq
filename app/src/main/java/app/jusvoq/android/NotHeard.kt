package app.jusvoq.android

/**
 * Decides whether to tell the user that nothing was understood. Only when somebody clearly spoke, and rarely: an app that keeps asking is
 * worse than a silent one. The limits come from `NotHeardTest`, which compares sentences with coughs, knocks and steady noise.
 */
internal class NotHeard(private val now: () -> Long) {
    private var at = 0L
    private var unanswered = 0

    /** The recognizer understood something. */
    fun understood() { unanswered = 0 }

    /**
     * [words]: the most words a partial result had. [voice]: null when the recognizer used its own microphone. [show]: false when the
     * message could not be shown, for example over a running task. Then it does not count.
     */
    fun ask(words: Int, voice: VoiceGate.Voice?, show: () -> Boolean = { true }): Boolean {
        if (!spoke(words, voice) || unanswered >= MOST || unanswered > 0 && now() - at < AGAIN_MS || !show()) return false
        at = now()
        unanswered++
        return true
    }

    companion object {
        /** In pieces of 40 ms. Hardly any cough is that long. */
        const val LONG = 30
        /** A recognizer that wrote words needs less proof, but a knock can also become a word. */
        const val WITH_WORDS = 8
        /** Nobody speaks to a phone for longer without one word being understood. */
        const val TOO_LONG = 250
        /** A fan or an engine is as loud all the time. A voice is not. */
        const val VARIES = 0.25
        /** Without a word understood in between. */
        const val AGAIN_MS = 60_000L
        const val MOST = 2

        fun spoke(words: Int, voice: VoiceGate.Voice?): Boolean = when {
            voice == null -> words >= 2
            words > 0 -> voice.loud >= WITH_WORDS
            else -> voice.loud in LONG..TOO_LONG && voice.variation >= VARIES
        }

        val SAID = Said("I didn't catch that. Say it again.", "ما سمعتك زين، قلها مرة ثانية.")
        val OFFLINE = Said("Speech needs the internet right now. You can type, and I'll listen again once it's back.",
            "الإملاء يحتاج إنترنت الحين. تقدر تكتب طلبك، وأرجع أسمعك إذا رجع النت.")
    }
}
