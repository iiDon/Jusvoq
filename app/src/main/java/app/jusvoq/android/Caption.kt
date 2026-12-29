package app.jusvoq.android

/** Decides when the assistant's reply is on the screen over other apps, and for how long. Holds no views. */
internal class CaptionState {
    var shown = ""
        private set
    private var last = ""
    private var talking = false
    private var hidden = false

    /**
     * Takes the newest reply. While [hidden] a finished reply counts as seen, so it does not come back later.
     * Returns the time until it should be cleared, [HOLD] to keep it, or null when nothing changed.
     */
    fun update(text: String, talking: Boolean, hidden: Boolean): Long? {
        val fresh = text != last || (this.hidden && !hidden && talking)
        val turned = talking != this.talking
        last = text
        this.talking = talking
        this.hidden = hidden
        if (hidden || text.isBlank()) {
            if (shown.isEmpty()) return null
            shown = ""
            return HOLD
        }
        if (fresh) shown = text
        if (shown.isEmpty() || (!fresh && !turned)) return null
        return if (talking) HOLD else readingTime(shown)
    }

    fun clear() { shown = "" }

    companion object {
        const val HOLD = -1L

        fun readingTime(text: String) = (2_500L + 60L * text.length).coerceAtMost(12_000L)

        /** Mostly right-to-left letters. An English app name at the start does not flip an Arabic reply. */
        fun rtl(text: String): Boolean {
            val letters = text.filter { it.isLetter() }
            val right = letters.count {
                val way = Character.getDirectionality(it)
                way == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC || way == Character.DIRECTIONALITY_RIGHT_TO_LEFT
            }
            return right > 0 && right * 2 >= letters.length
        }

        /** One line naming the sites behind a reply. A name is whole or missing, because a cut one could look like another site. */
        inline fun sites(hosts: List<String>, english: Boolean, fits: (String) -> Boolean): String? {
            for (n in hosts.size downTo 1) {
                val line = (if (english) "Sources: " else "المصادر: ") +
                    hosts.take(n).joinToString(if (english) ", " else "، ", transform = ::displayIdentifier)
                if (fits(line)) return line
            }
            return null
        }

        /** The end of [text], from a word start, that [fits]. */
        inline fun newest(text: String, fits: (String) -> Boolean): String {
            if (fits(text)) return text
            val starts = text.indices.filter { it > 0 && text[it - 1].isWhitespace() && !text[it].isWhitespace() }
            // The shorter the end, the surer it fits: look for the first start that does.
            var low = 0
            var high = starts.size
            while (low < high) {
                val mid = (low + high) / 2
                if (fits("…" + text.substring(starts[mid]))) high = mid else low = mid + 1
            }
            if (low < starts.size) return "…" + text.substring(starts[low])
            // One very long word, such as a web address.
            var from = starts.lastOrNull() ?: 0
            while (from < text.length - 1 && !fits("…" + text.substring(from))) from++
            return "…" + text.substring(from)
        }
    }
}
