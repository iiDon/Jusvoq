package app.jusvoq.android

/**
 * Notices when the words heard so far stop changing, so the model can be asked before the final transcript.
 * It only offers words. [Chat.prepare] may look and ask with them, and nothing acts before the final transcript.
 * [heardOut] tells whether the user is silent and everything was recognized, null when nobody knows. Then a shorter time is enough.
 * All calls belong on the main thread.
 */
internal class EarlyCue(
    private val later: (Long, () -> Unit) -> (() -> Unit),
    /** [talking]: the user may still be speaking. The same words are offered again when they are not. */
    private val offer: (cycle: Any, words: String, talking: Boolean) -> Unit,
    private val drop: () -> Unit,
    private val heardOut: () -> Boolean? = { null },
) {
    private var cycle: Any? = null
    private var words = ""
    private var timer: (() -> Unit)? = null
    private var stable = 0L // how long the words are the same

    fun partial(cycle: Any, text: String?) {
        val heard = text.orEmpty()
        if (cycle === this.cycle && key(heard) == key(words)) return
        discard() // the user is still talking: an earlier guess is wrong
        if (heard.isBlank()) return
        this.cycle = cycle
        words = heard
        stable = 0
        again(if (heardOut() == null) STABLE_MS else QUICK_MS)
    }

    private fun again(ms: Long) { timer = later(ms) { stable += ms; look() } }

    private fun look() {
        val silent = heardOut()
        if (silent == true || silent == null && stable >= STABLE_MS) return fire()
        if (stable == STABLE_MS) cycle?.let { offer(it, words, true) }
        again(if (stable < STABLE_MS) minOf(LOOK_MS, STABLE_MS - stable) else LOOK_MS)
    }

    /** The recognizer heard the end of the speech. The final words are still being worked out. */
    fun speechEnded() { if (timer != null) fire() }

    private fun fire() {
        timer?.invoke()
        timer = null
        cycle?.let { offer(it, words, false) }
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
        /** Enough once the user is silent. Chosen from a simulation of late partial words, see docs/speed-and-accuracy.md. */
        const val QUICK_MS = 120L
        private const val LOOK_MS = 40L
        private val spaces = Regex("\\s+")

        /** Two transcripts match only when every word and mark is the same, except for spacing and one last full stop. */
        fun key(text: String) = text.trim().replace(spaces, " ").removeSuffix(".")
    }
}
