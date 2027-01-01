package app.jusvoq.android

/**
 * A speech recognizer can give several readings of one sentence, the likeliest first. Another one is used only when the first is no
 * request the phone knows, and the other is one that is easy to undo and differs by a single word that sounds or looks the same.
 */
internal object OtherHearing {
    /** Letters recognizers mix in Arabic speech. */
    private val alike = listOf("طت", "تد", "غف", "قف", "تف", "قك", "غق", "سص", "ذز", "زظ", "ضظ", "حه", "ثس").flatMap { listOf(it[0] to it[1], it[1] to it[0]) }.toSet()
    private val harmless = Regex("(?:open|switch|volume|torch|settings) .*|press volume_(?:up|down)")
    /** One letter more or less turns these around. */
    private val opposite = setOf("on", "off", "of", "up", "down", "mute", "unmute", "enable", "disable")

    /** [scores] are Android's confidences, or null. [busy]: a task runs, so "stop" has something to end. */
    fun choose(readings: List<String>, scores: FloatArray?, apps: AppNames, busy: Boolean): String? {
        val first = readings.firstOrNull() ?: return null
        if (readings.size < 2 || first.isBlank()) return first
        val said = SpeechDraft.Prepared(first).withApps(apps)
        if (said.stop || said.unfinished || said.repeat || said.command != null || said.question != null || said.pausedQuestion || ContactRequest.expected(first)) return first
        val fits = readings.drop(1).withIndex().filter { (i, other) -> sure(scores, i + 1) && near(words(first), words(other)) }.mapNotNull { (_, other) ->
            val request = SpeechDraft.Prepared(other).withApps(apps)
            val does = if (request.stop) "stop".takeIf { busy } else request.command?.takeIf { !request.unfinished && harmless.matches(it) }
            does?.let { it to other }
        }
        // Two readings that do different things are no answer.
        return if (fits.map { it.first }.distinct().size == 1) fits[0].second else first
    }

    /** Not when the recognizer itself finds it far less likely. A missing confidence is -1. */
    private fun sure(scores: FloatArray?, at: Int): Boolean {
        val (first, other) = (scores?.getOrNull(0) ?: -1f) to (scores?.getOrNull(at) ?: -1f)
        return first < 0 || other < 0 || other >= first / 2
    }

    private fun words(text: String) = NumberRequest.fold(QuickRequest.normalized(text)).split(' ').filter { it.isNotEmpty() }

    internal fun near(a: List<String>, b: List<String>): Boolean {
        // "طف الواي" without its "فاي"
        if (b.size == a.size + 1) return b.indices.any { i -> i > 0 && b[i] == "فاي" && b[i - 1].endsWith("واي") && b.filterIndexed { at, _ -> at != i } == a }
        if (a.size != b.size) return false
        val (x, y) = a.indices.singleOrNull { a[it] != b[it] }?.let { a[it] to b[it] } ?: return false
        if (x in opposite || y in opposite) return false
        if (x.length != y.length) return false
        val (c, d) = x.indices.singleOrNull { x[it] != y[it] }?.let { x[it] to y[it] } ?: return false
        return (c to d) in alike || x.length >= 5 && c in 'a'..'z' && d in 'a'..'z'
    }
}
