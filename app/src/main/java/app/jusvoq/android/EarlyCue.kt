package app.jusvoq.android

/**
 * Notices when the words heard so far stop changing, so the model can be asked before the final transcript.
 * It only offers words. [Chat.prepare] may look and ask with them, and nothing acts before the final transcript.
 * All calls belong on the main thread.
 */
internal class EarlyCue(
    private val later: (Long, () -> Unit) -> (() -> Unit),
    private val offer: (cycle: Any, words: String) -> Unit,
    private val drop: () -> Unit,
) {
    private var cycle: Any? = null
    private var words = ""
    private var timer: (() -> Unit)? = null

    fun partial(cycle: Any, text: String?) {
        val heard = text.orEmpty()
        if (cycle === this.cycle && key(heard) == key(words)) return
        discard() // the user is still talking: an earlier guess is wrong
        if (heard.isBlank()) return
        this.cycle = cycle
        words = heard
        timer = later(STABLE_MS, ::fire)
    }

    /** The recognizer heard the end of the speech. The final words are still being worked out. */
    fun speechEnded() { if (timer != null) fire() }

    private fun fire() {
        timer?.invoke()
        timer = null
        cycle?.let { offer(it, words) }
    }

    /** The cycle is over, or its words changed. A request the final transcript already took over is not affected. */
    fun discard() {
        timer?.invoke()
        timer = null
        cycle = null
        words = ""
        drop()
    }

    companion object {
        const val STABLE_MS = 350L
        private val spaces = Regex("\\s+")

        /** Two transcripts match only when every word and mark is the same, except for spacing and one last full stop. */
        fun key(text: String) = text.trim().replace(spaces, " ").removeSuffix(".")
    }
}
