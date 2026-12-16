package app.jusvoq.android

/** One recognition cycle, owned by the main thread. Partial text never leaves this class. */
internal class SpeechDraft(private val now: () -> Long) {
    private var pending: Prepared? = null
    private var ended = false

    class Prepared(val text: String) {
        val stop = QuickRequest.stop(text)
        val repeat = QuickRequest.followUp(text)
        val command = QuickRequest.command(text, guide = false)
    }

    class Final(val request: Prepared, val reused: Boolean, private val at: Long, private val now: () -> Long) {
        private var reported = false

        fun firstDispatch(report: (Long, Boolean) -> Unit) {
            if (reported) return
            reported = true
            report(now() - at, reused)
        }
    }

    fun partial(text: String?) {
        if (ended || pending?.text == text) return
        pending = text?.takeIf { it.length <= 128 && it.isNotBlank() }?.let(::Prepared)
            ?.takeIf { it.stop || it.repeat || it.command != null }
    }

    fun cancel() {
        pending = null
        ended = true
    }

    fun finish(text: String?): Final? {
        if (ended) return null
        val at = now()
        val match = pending?.takeIf { it.text == text }
        cancel()
        if (text.isNullOrBlank()) return null
        return Final(match ?: Prepared(text), match != null, at, now)
    }
}
