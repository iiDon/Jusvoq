package app.jusvoq.android

/**
 * Decides, while a reply is read aloud, whether the microphone hears a person. One is made for each reply.
 * [reply] is null when only the user hears the reply. Otherwise the microphone hears it too, and a voice must be clearly
 * louder than the reply can be at that moment. A missed interruption is fine. Taking our own voice for the user is not.
 * Until [until] the user may still be going on with the sentence before. On a speaker that is noticed from the first moment
 * when [echo] tells how loud replies are in the microphone. Without it the first second is only used to learn that.
 */
internal class ReplyEar(private val reply: ReplySound?, private val echo: Echo? = null, private val until: Long = 0) {
    /** [share] of a reply that comes back into the microphone at its start, at worst. [loudest] is its loudest moment. */
    class Echo(val share: Double, val loudest: Double, val margin: Double = FIRST_MARGIN) {
        /** The loudness a voice needs at any moment of such a reply. */
        val level get() = share * loudest * margin
        /** From an earlier session. The phone can lie somewhere else now, so a voice has to be louder. */
        fun remembered() = Echo(share, loudest, OLD_MARGIN)
    }

    private var first = 0.0

    private var voiced = 0
    private var gap = 0
    private var learned = 0
    private var share = 0.0 // how much of the reply comes back into the microphone, at worst
    private var burst = 0.0
    private var since = 0 // pieces since the voice that counts now began
    private var clear = 0 // its pieces that are clearly louder than the reply can be
    private var clearGap = 0
    private var clearSince = 0
    private val heard = ArrayDeque<Pair<Double, Long>>() // loudness of that voice, with its gaps
    private var audible = 0 // pieces since the first sound of the reply

    /** Which of the latest pieces hold the reply and not yet the person, counted from the last one. On a speaker nobody may take them for words. */
    @get:Synchronized val own get() = if (reply == null) IntRange.EMPTY else (if (voiced > 0) person + ONSET else 0) + 1..audible

    /** Pieces since the person began. A long soft part before the clear one was more likely the reply. */
    private val person get() = if (clear > 0) minOf(since, clearSince + SOFT) else since
    /** How much sound has to be kept so that the first word is in it. */
    @get:Synchronized val needs get() = if (reply == null || voiced == 0) KEEP else maxOf(KEEP, person + ONSET)

    /** What this reply taught about the next one. Null when it was too short. Read after the reply. */
    @get:Synchronized val learnedEcho get() = if (reply == null || learned < LEARN) null else Echo(first, reply.loudest())

    /** [level] is the loudness of 40 ms of sound, [room] how loud it is here when nobody talks. */
    @Synchronized
    fun hear(level: Double, room: Double, at: Long): Boolean {
        if (reply == null) return sustained(level > (room * 3).coerceIn(260.0, 1800.0), PRIVATE)
        if (reply.began(at)) audible++
        val own = reply.near(at)
        if (echo != null && learned < LEARN && (at <= until || voiced > 0)) {
            // What this reply already showed counts at once, when it is more.
            val known = if (echo.margin > FIRST_MARGIN) maxOf(echo.share, share) else echo.share
            val voice = level > maxOf(room(room), (own ?: 0.0) * known * echo.margin)
            if (voice && own != null && own >= AUDIBLE) burst = maxOf(burst, level / own)
            if (sustained(voice, PRIVATE)) return true
            if (voiced > 0) return false
        }
        if (own == null) { // nothing to compare with
            voiced = 0
            return false
        }
        val ratio = if (own < AUDIBLE) 0.0 else level / own
        if (learned < LEARN) {
            if (own >= AUDIBLE) learned++
            share = maxOf(share, ratio, burst) // a burst that ended was no person
            burst = 0.0
            first = share
            return false
        }
        val voice = level > maxOf(room(room), own * share * MARGIN)
        val person = person(voice, level > maxOf(room(room), own * share * SURE), level, at)
        if (voice) burst = maxOf(burst, ratio) else if (own >= AUDIBLE) share = maxOf(share * 0.99, ratio)
        if (voiced == 0) { // too short for a person, so it was the reply or a noise
            share = maxOf(share, burst)
            burst = 0.0
        }
        return person
    }

    /**
     * Words have gaps, and a "t" or a "p" is silence, so up to [PAUSE] pieces may be missing between two loud ones. Our own reply can
     * also get louder in the room from one moment to the next. Then the loudness goes up and down together with it, and it is no person.
     */
    private fun person(voice: Boolean, clearly: Boolean, level: Double, at: Long): Boolean {
        if (voice) { if (voiced++ == 0) since = 0; gap = 0 } else if (voiced > 0 && ++gap > PAUSE) { voiced = 0; gap = 0 }
        if (clearly) { if (clear++ == 0) clearSince = 0; clearGap = 0 } else if (clear > 0 && ++clearGap > PAUSE) clear = 0
        if (voiced == 0) { clear = 0; heard.clear(); return false }
        since++
        clearSince++
        heard.addLast(level to at)
        if (heard.size > MOST) heard.removeFirst()
        return clear >= SPEAKER && reply!!.follows(heard) < ALIKE
    }

    private fun sustained(voice: Boolean, needed: Int): Boolean {
        if (voice) { if (voiced++ == 0) since = 0; gap = 0 } else if (voiced > 0 && ++gap > 2) { voiced = 0; gap = 0 }
        since++
        return voiced >= needed
    }

    companion object {
        // In pieces of 40 ms.
        const val PRIVATE = 5
        const val SPEAKER = 10
        const val LEARN = 25
        const val KEEP = 18 // the voice until it counts, and a moment before it
        const val PAUSE = 6
        const val SOFT = 8
        private const val MOST = 100
        const val ONSET = 2 // a first letter can be softer than what counts as a voice
        const val MARGIN = 2.5 // below it a sound teaches how loud the reply comes back
        const val SURE = 4.0 // above it a sound counts as a person
        /** Of 1. See `InterruptTest`. */
        const val ALIKE = 0.7
        const val FIRST_MARGIN = 4.0 // the echo of an earlier reply is only a guess
        /** See `EchoBookTest`: no reply stops itself while the echo is up to four times what it was. */
        const val OLD_MARGIN = 8.0
        const val AUDIBLE = 200.0

        /** The loudness a voice needs in a room this loud, while a speaker plays. */
        fun room(floor: Double) = (floor * 4).coerceIn(500.0, 2500.0)
    }
}

/**
 * How loud the reply is over time, from the sound the speech engine hands to Android. The engine works ahead, so each
 * piece gets the time when it is heard. Only loudness is kept. The engine's threads write, the microphone's reads.
 */
internal class ReplySound(private val now: () -> Long) {
    private val levels = ArrayList<Double>()
    private var rest = ByteArray(0)
    private var rate = 0
    private var piece = 0
    private var start: Long? = null
    private var first: Long? = null // [start] also moves when a part comes late
    /** Where each part of the reply begins in [levels]. A part is a text of its own for the engine. */
    private val parts = HashMap<Int, Int>()
    private var loudest = 0.0

    /** The sound is 16-bit with [channels] channels. Without this call nothing is known about the reply. */
    @Synchronized
    fun format(rate: Int, channels: Int, part: Int = 0) {
        rest = ByteArray(0)
        parts[part] = levels.size
        this.rate = rate
        piece = rate / 25 * channels * 2
    }

    @Synchronized
    fun add(pcm: ByteArray) {
        if (piece <= 0) return
        val all = rest + pcm
        var from = 0
        while (all.size - from >= piece) {
            val level = CallAudio.loudness(all, from, piece)
            levels += level
            loudest = maxOf(loudest, level)
            from += piece
        }
        rest = all.copyOfRange(from, all.size)
    }

    /** The engine is at [frame] of this [part] now. This also corrects the time after a hiccup. */
    @Synchronized
    fun reached(frame: Int, part: Int = 0) {
        start = now() - (parts[part] ?: levels.size) * 40L - if (rate > 0) frame * 1000L / rate else 0
        first = minOf(first ?: Long.MAX_VALUE, start!!)
    }

    /** The reply could be heard by then. */
    @Synchronized
    fun began(at: Long) = first.let { it != null && at >= it }

    @Synchronized
    fun loudest() = loudest

    /** How much [heard] goes up and down like the reply did at most 0.4 s before, from -1 to 1. */
    @Synchronized
    fun follows(heard: List<Pair<Double, Long>>): Double {
        val begin = start ?: return 1.0
        val mean = heard.sumOf { it.first } / heard.size
        val spread = heard.sumOf { (level, _) -> (level - mean) * (level - mean) }
        return (0..AROUND).maxOf { late ->
            val own = heard.map { (_, at) -> levels.getOrElse(((at - begin) / 40).toInt() - late) { 0.0 } }
            val middle = own.sum() / own.size
            val both = spread * own.sumOf { (it - middle) * (it - middle) }
            if (both <= 0.0) 0.0 else heard.indices.sumOf { (heard[it].first - mean) * (own[it] - middle) } / kotlin.math.sqrt(both)
        }
    }

    /**
     * The loudest moment around [at]. The width covers slow speakers, echo in the room and an inexact start.
     * Null when nothing is known. Past the known sound it is the loudest moment of all.
     */
    @Synchronized
    fun near(at: Long): Double? {
        val begin = start ?: return null
        if (levels.isEmpty()) return null
        val middle = ((at - begin) / 40).toInt()
        if (middle > levels.lastIndex) return loudest
        return (middle - AROUND..middle + AROUND).maxOf { levels.getOrElse(it) { 0.0 } }
    }

    private companion object { const val AROUND = 10 }
}

/**
 * One reply being read, in one or more parts. It is one reading from its first word to its last: while the next part is still on its
 * way it is not over, so the microphone stays closed. [key]: who sends the parts, null for a reply that is complete.
 */
internal class Reading(private val id: String, val sound: ReplySound, val key: Any? = null) {
    /** Everything given to the engine so far. */
    @Volatile var text = ""
        private set
    private var asked = 0
    /** The engine can refuse a part while an earlier one is still heard. */
    private val done = HashSet<Int>()
    var open = key != null
        private set
    val over get() = !open && done.size >= asked

    /** The engine's name for this part. */
    fun next(part: String): String {
        text = if (text.isEmpty()) part else "$text $part"
        return "$id.${asked++}"
    }

    /** Which part [utterance] is, or null when it belongs to another reading. */
    fun part(utterance: String): Int? = utterance.takeIf { it.startsWith("$id.") }?.substringAfter('.')?.toIntOrNull()

    fun read(utterance: String) { part(utterance)?.let(done::add) }
    fun end() { open = false }
}

/**
 * The rules around a stopped reply, for one session. After a voice stopped a reply on a speaker, its words are compared
 * with that reply, and too many doubtful ones turn this off. All calls belong on the main thread.
 */
internal class Interruptions {
    private class Cut(val reply: String, val speaker: Boolean)

    private var cut: Cut? = null
    private var wrong = 0
    private var inARow = 0

    /** True while the words that stopped a reply on a speaker are not final. Nothing may be done with them yet. */
    val doubtful get() = cut?.speaker == true

    /**
     * May a voice stop the next reply? [proven] means the recognizer is known to take our sound.
     * On a speaker this needs an echo canceller. Two interruptions in a row also pause it there until a normal request,
     * so even a reply that got past every other check cannot keep answering itself.
     */
    fun allowed(muted: Boolean, proven: Boolean, private: Boolean, canceller: Boolean) =
        !muted && proven && (private || canceller && wrong < LIMIT && inARow < LIMIT)

    /** A voice stopped [reply]. */
    fun stopped(reply: String, speaker: Boolean) {
        cut = Cut(reply, speaker)
        if (speaker) inARow++
    }

    /** The recognizer's answer, null when it has no words. True when they may be used as the user's request. */
    fun settle(words: SpeechDraft.Prepared?): Boolean {
        val last = cut
        cut = null
        if (last == null || !last.speaker) {
            if (words != null) inARow = 0
            return words != null
        }
        // "Stop" is always safe: it can only end something.
        val real = words != null && (words.stop || !repeats(words.text, last.reply))
        if (!real) wrong++
        return real
    }

    /** The user muted, typed or touched before the words were known. That says nothing about the interruption. */
    fun forget() { cut = null }

    companion object {
        const val LIMIT = 2
        private val between = Regex("[^\\p{L}\\p{N}]+")

        private fun split(text: String) = Rules.norm(text).split(between).filter(String::isNotEmpty)

        /** True when most of [heard] is in [reply] in the same order. A recognizer may mishear a word or two. */
        fun repeats(heard: String, reply: String): Boolean {
            val a = split(heard)
            val b = split(reply)
            if (a.isEmpty()) return true
            var row = IntArray(b.size + 1)
            for (word in a) {
                val next = IntArray(b.size + 1)
                for (i in b.indices) next[i + 1] = if (b[i] == word) row[i] + 1 else maxOf(row[i + 1], next[i])
                row = next
            }
            return row.last() >= a.size * 0.75
        }
    }
}
