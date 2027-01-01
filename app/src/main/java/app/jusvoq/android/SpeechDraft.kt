package app.jusvoq.android

/**
 * One recognition cycle. Recognizer callbacks arrive on the main thread, but the cycle stays correct
 * if a cancel, mute or session close lands from another thread: a cycle yields at most one final.
 * Partial text never leaves this class. [EarlyCue] sees it separately, and nothing it starts can act.
 */
internal class SpeechDraft(private val now: () -> Long) {
    private var pending: Prepared? = null
    private var ended = false

    class Prepared(val text: String, apps: AppNames = AppNames.NONE) {
        val stop: Boolean
        val unfinished: Boolean
        val repeat: Boolean
        val command: String?
        /** The [command] only opens results, and the user wants one of them played. */
        val plays: Boolean
        /** Only the words. Whether such a contact exists is not known here. */
        val contact: ContactRequest?
        /** Something the phone answers itself. It changes nothing, so it is separate from [command]. */
        val question: PhoneQuestion?
        val pausedQuestion: Boolean

        init {
            val match = QuickRequest.Match.from(text, apps)
            stop = match.stop
            unfinished = match.unfinished
            repeat = match.repeat
            command = match.command
            plays = command != null && match.plays
            contact = if (stop || unfinished || repeat || command != null) null else match.contact
            question = match.question
            pausedQuestion = match.pausedQuestion
        }

        /** The same words, now also compared with the installed apps. Nothing already recognized changes. */
        fun withApps(apps: AppNames) =
            if (apps === AppNames.NONE || stop || unfinished || repeat || command != null) this else Prepared(text, apps)
    }

    class Final(val request: Prepared, val reused: Boolean, private val at: Long, private val now: () -> Long) {
        private var reported = false
        /** When the user's voice and its sound ended. Only times. */
        var sound: VoiceGate.Sound? = null
        /** The average loudness of the voice. Null when the recognizer used its own microphone. */
        var loud: Double? = null

        fun firstDispatch(report: (Long, Boolean) -> Unit) {
            synchronized(this) {
                if (reported) return
                reported = true
            }
            report(now() - at, reused)
        }
    }

    @Synchronized
    fun partial(text: String?) {
        if (ended || pending?.text == text) return
        pending = text?.takeIf { it.length <= 128 && it.isNotBlank() }?.let(::Prepared)
            ?.takeIf { it.stop || it.repeat || it.command != null || it.contact != null || it.question != null }
    }

    @Synchronized
    fun cancel() {
        pending = null
        ended = true
    }

    @Synchronized
    fun finish(text: String?): Final? {
        if (ended) return null
        val at = now()
        val match = pending?.takeIf { it.text == text }
        cancel()
        if (text.isNullOrBlank()) return null
        return Final(match ?: Prepared(text), match != null, at, now)
    }
}
