package app.jusvoq.android

/**
 * The words of one recognizer cycle. Google's newer speech service sends its newest words in a field of their own, and
 * marks the complete sentence as final in a last partial result. The final result after it is empty.
 */
internal class HeardWords {
    private var final = ""

    /** All words so far. [newest] are the ones that may still change, and [marked] says that nothing changes any more. */
    fun partial(settled: String?, newest: String?, marked: Boolean): String? {
        if (marked && !settled.isNullOrBlank()) final = joined(final, settled)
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
