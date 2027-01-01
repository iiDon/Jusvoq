package app.jusvoq.android

/**
 * The words of one recognizer cycle. Google's newer speech service sends its newest words in a field of their own, and
 * marks the complete sentence as final in a last partial result. The final result after it is empty.
 */
internal class HeardWords {
    private var final = ""

    /** Every reading of the sentence and Android's confidences, where that last partial result has them. Empty once there are several parts. */
    var readings = emptyList<String>()
        private set
    var scores: FloatArray? = null
        private set

    /** All words so far. [newest] are the ones that may still change, and [marked] says that nothing changes any more. */
    fun partial(settled: String?, newest: String?, marked: Boolean, all: List<String> = emptyList(), scores: FloatArray? = null): String? {
        if (marked && !settled.isNullOrBlank()) {
            val whole = final.isEmpty()
            final = joined(final, settled)
            readings = if (whole) all else emptyList()
            this.scores = scores.takeIf { whole }
        }
        return if (newest.isNullOrBlank()) settled else joined(settled.orEmpty(), newest)
    }

    /** The words to act on once the recognizer is done. Words that were never marked as final do not count. */
    fun result(text: String?) = if (text.isNullOrBlank()) final.ifEmpty { text } else text

    private fun joined(a: String, b: String) = listOf(a.trim(), b.trim()).filter { it.isNotEmpty() }.joinToString(" ")

    companion object {
        const val NEWEST = "android.speech.extra.UNSTABLE_TEXT"
        const val MARKED = "final_result"
    }
}
