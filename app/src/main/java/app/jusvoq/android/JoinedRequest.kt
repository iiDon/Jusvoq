package app.jusvoq.android

/**
 * Two or three complete requests in one sentence: "طف الواي فاي والبلوتوث", "turn off Wi-Fi and open WhatsApp". The phone runs them only
 * when every part is by itself a request it knows, and when their order and meaning leave no doubt. Otherwise the model gets the whole
 * sentence. Nothing runs before all parts are understood.
 */
internal object JoinedRequest {
    const val MOST = 3
    private const val MAX_KEY = 128
    private const val MAX_CUTS = 6

    /** [text]: the part as a complete plain request, "طف البلوتوث" also when only "والبلوتوث" was said. [then]: after the one before it. */
    class Part(val line: String, val text: String, val then: Boolean = false)

    /** [parts] as they were said, [lines] in the order they run. */
    class Joined(val parts: List<Part>, val lines: List<String>) {
        val command get() = lines.joinToString("\n")
        val last get() = parts.last()
    }

    /** The commands of one request, in the order they run. */
    fun lines(command: String) = command.split('\n')

    private val and = setOf("و", "and")
    private val then = setOf("ثم", "وثم", "بعدين", "وبعدين", "بعدها", "وبعدها", "then")
    private val also = Regex("^(?:also|كمان|برضو|برضه) | (?:also|too|as well|كمان|برضو|برضه)$")

    /** A place where a new part may begin. It starts at word [next], with its joined "و" taken off when [bare]. */
    private class Cut(val at: Int, val next: Int, val bare: Boolean, val then: Boolean)

    private fun cut(words: List<String>, at: Int): List<Cut> {
        if (at > 0 && words[at - 1] in and + then) return emptyList()
        var next = at
        while (next < words.size && next < at + 2 && words[next] in and + then) next++
        if (next >= words.size) return emptyList()
        val later = words.subList(at, next).any { it in then }
        val plain = next > at || at > 0 && words[at - 1].last() in ",،"
        return listOfNotNull(Cut(at, next, false, later).takeIf { plain },
            // "وخل", but also a word of its own such as "وضع": then the part does not become a request.
            Cut(at, next, true, later).takeIf { words[next].length > 2 && words[next][0] == 'و' })
    }

    private val around = Regex("(turn|switch) (?!(?:on|off) )(.+) (on|off)")

    /** [key] is normalized by [QuickRequest]. [single] knows one complete request. Null in any doubt. */
    fun of(key: String, single: (String) -> String?): Joined? {
        if (key.length > MAX_KEY) return null
        val text = key.trimEnd('?', '؟', ' ')
        val asked = !PlainRequest.of("$text?").endsWith('?')
        if (text.length != key.length && !asked) return null
        val found = Reading(text.split(' '), asked, single).all(0, false, null, false)
            // "Turn Wi-Fi and Bluetooth off"
            .ifEmpty { around.matchEntire(PlainRequest.of(text))?.destructured?.let { (verb, names, state) -> Reading("$verb $state $names".split(' '), false, single).all(0, false, null, false) }.orEmpty() }
        val parts = found.filter { it.size > 1 }.distinctBy { all -> all.map { it.line } }.singleOrNull() ?: return null
        if (!fits(parts)) return null
        return Joined(parts, order(parts) ?: return null)
    }

    /** "والبلوتوث" or "and open WhatsApp" a moment after [before] ran. Null when it is no clear addition to that. */
    fun more(key: String, before: Joined, single: (String) -> String?): Joined? {
        val text = key.trimEnd('?', '؟', ' ')
        if (text.length != key.length || text.length > MAX_KEY) return null
        val words = text.split(' ')
        val starts = cut(words, 0).ifEmpty { if (also.find(text)?.range?.first == 0) listOf(Cut(0, 0, false, false)) else return null }
        val parts = starts.flatMap { Reading(words, false, single).all(it.next, it.bare, before.last, it.then) }
            .distinctBy { all -> all.map { it.line } }.singleOrNull() ?: return null
        // What ran already may be left again. Everything else must fit as if it had been said at once.
        val old = before.parts.filter { !front(it.line) || parts.any { new -> new.line.startsWith("media ") || new.line.startsWith("torch ") } }
        return if (fits(old + parts)) Joined(parts, order(parts) ?: return null) else null
    }

    /** One complete request by itself, as the start of a later [more]. */
    fun one(key: String, line: String) = if (!allowed(line)) null else Part(line, plain(key)).let { Joined(listOf(it), listOf(line)) }

    private fun plain(text: String) = NumberRequest.fold(PlainRequest.of(text))

    private class Reading(val words: List<String>, val asked: Boolean, val single: (String) -> String?) {
        private val cuts = (1 until words.size).flatMap { cut(words, it) }

        /** Every way to read the words from [start] on as complete parts. */
        fun all(start: Int, bare: Boolean, before: Part?, then: Boolean, left: Int = MOST): List<List<Part>> {
            if (left == 0 || cuts.size > MAX_CUTS) return emptyList()
            fun text(end: Int) = words.subList(start, end).joinToString(" ").let { if (bare) it.drop(1) else it }.trimEnd(',', '،', ' ')
            val whole = part(text(words.size), before, then)?.let { listOf(listOf(it)) }.orEmpty()
            return whole + cuts.filter { it.at > start }.groupBy { it.at }.flatMap { (at, ways) ->
                val first = part(text(at), before, then) ?: return@flatMap emptyList()
                ways.flatMap { all(it.next, it.bare, first, it.then, left - 1) }.map { listOf(first) + it }
            }
        }

        private fun part(said: String, before: Part?, then: Boolean): Part? {
            val text = if (before == null) said else said.replace(also, "")
            if (text.isBlank()) return null
            // "ممكن تشغل الواي فاي وتطفي البلوتوث": the question is for both.
            for (full in listOfNotNull(text, "ممكن $text".takeIf { asked && before != null })) single(full)?.let { return if (allowed(it)) Part(it, plain(full), then) else null }
            val verb = before?.let { verb.find(it.text)?.value } ?: return null
            val full = "$verb $text"
            val line = single(full) ?: return null
            return Part(line, full, then).takeIf { state(line) != null && state(line) == state(before.line) }
        }
    }

    /** What holds for several things: "طف الواي فاي والبلوتوث". In the spelling of [NumberRequest.fold] and [PlainRequest]. */
    private val verb = Regex("^(?:(?:turn|switch) (?:on|off|up|down)|enable|disable|activate|deactivate|raise|lower|increase|decrease|reduce|" +
        "شغل|فعل|طف|اقفل|سكر|اغلق|وقف|عطل|الغ|افصل|شيل|ارفع|عل|زد|نزل|قصر|اخفض|وطي|خفف|قلل)(?= )")

    private fun state(line: String) = when {
        line == "press volume_up" || line == "switch brightness up" -> "up"
        line == "press volume_down" || line == "switch brightness down" -> "down"
        line.startsWith("torch ") || line.startsWith("switch ") -> line.substringAfterLast(' ').takeIf { it == "on" || it == "off" }
        else -> null
    }

    private fun allowed(line: String) = '\n' !in line && (line.substringBefore(' ') in setOf("open", "switch", "settings", "torch", "volume", "media", "timer", "alarm") ||
        line == "press volume_up" || line == "press volume_down")

    /** An app or page the user wants to see at the end. */
    private fun front(line: String) = line.startsWith("open ") || line.startsWith("settings ")

    /** Two parts about the same thing contradict or repeat each other. */
    private fun about(line: String) = when {
        front(line) -> "front"
        line.startsWith("press volume_") -> "volume"
        line.startsWith("switch ") -> line.substringBeforeLast(' ')
        else -> line.substringBefore(' ')
    }

    private val radios = setOf("switch wifi", "switch bluetooth", "switch mobile_data")
    private val ends = Regex(".* off|torch on|media .*|volume (?:mute|0)|switch ringer (?:silent|vibrate)")

    private fun fits(parts: List<Part>): Boolean {
        val things = parts.map { about(it.line) }
        if (things.toSet().size != things.size) return false
        // Airplane mode turns these off itself, or leaves them on.
        if ("switch airplane" in things && things.any { it in radios }) return false
        // Silent mode and Do Not Disturb change each other.
        if ("switch dnd" in things && parts.any { it.line == "switch ringer silent" || it.line == "switch ringer ring" }) return false
        // "Open Settings and turn on Bluetooth" names the way to the switch, not a page to end on.
        if (parts.any { it.line == "settings home" || it.line == "open \"com.android.settings\"" }) return false
        val app = parts.firstOrNull { it.line.startsWith("open ") }?.line
        // "Open Spotify and play music" means its music, and the camera needs the flashlight itself.
        if (app != null && parts.any { it.line.startsWith("media ") && it.line != "media pause" }) return false
        if (app != null && "camera" in app.lowercase() && "torch" in things) return false
        // "Set a timer for ten minutes and stop the music" can mean when it rings, and "… and turn on the flashlight" for so long.
        for ((i, p) in parts.withIndex()) if (p.line.startsWith("timer ") || p.line.startsWith("alarm ")) {
            val later = parts.drop(i + 1)
            if (later.any { it.then } || p.line.startsWith("timer ") && later.any { ends.matches(it.line) }) return false
        }
        return true
    }

    /** As said, but what should stay in front comes last. Null when that could change the meaning. */
    private fun order(parts: List<Part>): List<String>? {
        val at = parts.indexOfFirst { front(it.line) }
        val later = if (at < 0) emptyList() else parts.drop(at + 1)
        // An app that opens before the internet goes off can still load.
        if (later.any { it.then || it.line in setOf("switch wifi off", "switch mobile_data off", "switch airplane on") }) return null
        return (parts.filterIndexed { i, _ -> i != at } + listOfNotNull(parts.getOrNull(at))).map { it.line }
    }
}
