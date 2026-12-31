package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A voice that can start a reply before all of it is there. [key] is one reply: words of a stopped or replaced one are ignored. */
internal interface PartVoice {
    fun begin(key: Any, text: String)
    fun add(key: Any, text: String)
    /** Nothing follows [rest], which may be empty. */
    fun end(key: Any, rest: String)
    /** At once. Not reported as stopped by the user. */
    fun stop(key: Any)
}

/**
 * One model reply that is read while it arrives. It travels with the request, and the reader of the stream gives it only text of a
 * message that the server marked as the final answer when it began (`phase` on response.output_item.added). Text before a tool call
 * never gets here. Without the mark nothing is said early and the whole reply is read at its end, as always.
 *
 * A request made before the user's final words has no voice: it only collects, until [adopt] gives it one.
 */
internal class LiveReply(private val silent: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LiveReply>

    constructor(voice: PartVoice, silent: String, mayStart: () -> Boolean, starting: () -> Unit) : this(silent) { adopt(voice, mayStart, starting) }

    private var voice: PartVoice? = null
    private var mayStart: () -> Boolean = { false }
    private var starting: () -> Unit = {}
    private val raw = StringBuilder()
    private var search = false
    private var at = 0 // everything before it was released
    private var ready = ""
    private var held = false
    private var over = false

    /** The words given to the voice so far, cleaned like a whole reply. */
    @Volatile var spoken = ""
        private set
    val started get() = spoken.isNotEmpty()
    /** The user stopped the voice, so no more of this reply is read. */
    @Volatile var cut = false
        private set
    /** Ends the request that still writes this reply. */
    @Volatile var giveUp: () -> Unit = {}
    @Volatile var gaveUp = false
        private set

    private fun clean(text: String) = Call.plain(if (search) WebSearch.spoken(text) else text)

    /**
     * The reply is wanted: what is there already is read at once, and the rest as it comes. Text can arrive at the same moment, and
     * this lock keeps every word in order and only once.
     * [mayStart]: false while the user may still be talking. Asked again with every piece of text.
     */
    @Synchronized
    fun adopt(voice: PartVoice, mayStart: () -> Boolean, starting: () -> Unit) {
        this.voice = voice
        this.mayStart = mayStart
        this.starting = starting
        if (!over) say()
    }

    /** A stream begins. A second one for the same reply means that the first came to nothing. */
    @Synchronized
    fun open(search: Boolean) {
        if (raw.isNotEmpty()) withdraw()
        this.search = search
    }

    @Synchronized
    fun text(piece: String) {
        raw.append(piece)
        if (over) return
        if (silent in raw) return withdraw()
        if (!held) release()
        say()
    }

    private fun say() {
        val voice = voice ?: return
        if (ready.length <= spoken.length || !started && !mayStart()) return
        val part = ready.substring(spoken.length).trim()
        val first = !started
        spoken = ready
        if (first) { starting(); voice.begin(this, part) } else voice.add(this, part)
    }

    private fun release() {
        val end = Sentences.end(raw, at)
        if (end < 0) return
        at = end
        val text = raw.substring(0, end)
        // A list of sources is dropped as a whole, which needs all of it.
        if (search && WebSearch.names(text)) { held = true; return }
        val clean = clean(text)
        if (clean.startsWith(ready)) ready = clean else held = true
    }

    /** The rest is read at the end only. */
    @Synchronized
    fun hold() { held = true }

    /** What was said was not the final answer after all, or the stream failed. */
    @Synchronized
    fun withdraw() {
        if (started && !over) voice?.stop(this)
        over = true
    }

    /** New words from the user replace this reply. Harmless when it is complete. */
    @Synchronized
    fun replaced() {
        withdraw()
        if (started) { gaveUp = true; giveUp() }
    }

    @Synchronized
    fun stoppedByUser() {
        if (!started) return
        cut = true
        over = true
    }

    /** [reply] is complete and already cleaned. True when nothing else has to read it. */
    @Synchronized
    fun finish(reply: String): Boolean {
        if (cut) return true
        if (!started || over) return false
        over = true
        val last = spoken
        val from = if (reply.startsWith(last)) last.length else {
            // Cleaning all of it changed what was before. Go on after the last words that were said.
            val end = last.takeLast(40)
            reply.lastIndexOf(end).let { if (it < 0) 0 else it + end.length }
        }
        spoken = reply
        voice?.end(this, reply.substring(from).trim())
        return true
    }
}

/** Where a text that is still being written can be cut for reading. A missed end only means that a part gets longer. */
internal object Sentences {
    private const val CLOSERS = "\"'”’»)]*_`"
    private val short = setOf("mr", "mrs", "ms", "dr", "prof", "st", "sr", "jr", "vs", "etc", "no", "inc", "ltd", "co", "corp", "approx", "dept", "est", "fig", "min", "max",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "mon", "tue", "wed", "thu", "fri", "sat", "sun", "الخ", "إلخ", "هـ")

    /** The end of the last complete sentence after [from], when something follows it. Otherwise -1. */
    fun end(text: CharSequence, from: Int): Int {
        var found = -1
        var line = text.lastIndexOf('\n', from - 1) + 1
        val lastWord = text.indexOfLast { !it.isWhitespace() }
        for (i in from until text.length) {
            var end = -1
            when (text[i]) {
                '\n' -> {
                    val words = text.subSequence(line, i).trim { it.isWhitespace() || it in "*_#" }
                    // A line like "Steps:" belongs to what comes below it.
                    if (words.isNotEmpty() && !words.endsWith(':') && !words.endsWith('：')) end = i
                    line = i + 1
                }
                '.', '!', '?', '؟' -> if (text[i] != '.' || stop(text, line, i)) end = after(text, i + 1)
            }
            if (end in 1..lastWord && whole(text, from, end)) found = end
        }
        return found
    }

    /** Past closing quotes, brackets and citation marks. -1 when the sentence does not end here. */
    private fun after(text: CharSequence, from: Int): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == '\uE200') i = text.indexOf('\uE201', i).also { if (it < 0) return -1 } + 1
            else if (text[i] in CLOSERS) i++
            else return if (text[i].isWhitespace()) i else -1
        }
        return -1
    }

    /** False for the full stop of a number, an abbreviation, an initial, a list item or "...". */
    private fun stop(text: CharSequence, line: Int, at: Int): Boolean {
        var from = at
        while (from > line && !text[from - 1].isWhitespace()) from--
        val word = text.subSequence(from, at).trim { !it.isLetterOrDigit() && it != '.' && it != 'ـ' }.toString().lowercase()
        return !text.subSequence(from, at).endsWith('.') && !(word.length == 1 && word[0].isLetter()) && word !in short &&
            !(word.isNotEmpty() && word.all { it.isDigit() }) && !(('.' in word) && word.split('.').all { it.length <= 1 })
    }

    /** No bracket, mark or bold text is still open between [from] and [end]. */
    private fun whole(text: CharSequence, from: Int, end: Int): Boolean {
        var round = 0; var square = 0; var marks = 0; var code = 0; var bold = 0
        var tag = -1
        for (i in from until end) when (text[i]) {
            '(', '（' -> round++
            ')', '）' -> if (round > 0) round--
            '[' -> square++
            ']' -> if (square > 0) square--
            '【', '\uE200' -> marks++
            '】', '\uE201' -> if (marks > 0) marks--
            '`' -> code++
            '*' -> if (i > from && text[i - 1] == '*') bold++
            '<' -> tag = i
            '>' -> tag = -1
        }
        // [Call.plain] takes at most 200 characters for a tag.
        return round == 0 && square == 0 && marks == 0 && code % 2 == 0 && bold % 2 == 0 && (tag < 0 || end - tag > 202)
    }
}
