package app.jusvoq.android

import kotlin.math.pow

/**
 * Notices that the session hears a room and not its user. The model answers `[silent]` to speech that is not for it, but only after the
 * words and the screen were sent. After a few such answers in a row the early requests stop, and after more of them a sentence is only
 * sent when something speaks for the user. Any real use brings everything back. The numbers come from `RoomTalkTest`.
 */
internal class RoomTalk(private val now: () -> Long) {
    private val silent = ArrayDeque<Long>()
    private val held = ArrayDeque<Pair<Long, Set<String>>>() // what was not sent lately
    private val mine = ArrayDeque<Double>() // loudness of sentences that were for Jusvoq
    private val others = ArrayDeque<Double>()
    private var waiting = false
    private var otherAt = 0L // the last sentence that was for nobody here
    private var roomAt: Long? = null // when it last began to wait
    private var toldAt: Long? = null
    private var askedAt: Long? = null

    /** An early request may still be made. Each one more is the double price for somebody else's words. */
    val early: Boolean @Synchronized get() = !waiting && recent() < NO_EARLY

    /** May this spoken sentence go to the model? [loud]: its average loudness, null when the recognizer uses its own microphone. */
    @Synchronized
    fun pass(text: String, loud: Double?): Boolean {
        if (!waiting) return true
        while (held.isNotEmpty() && now() - held.first().first > REPEAT_MS) held.removeFirst()
        val words = Rules.norm(text).split(' ').filter { it.length > 1 }.toSet()
        // Somebody who was not heard says it again. A television does not.
        val again = words.isNotEmpty() && held.any { (_, old) -> words.count(old::contains) * 10 >= maxOf(words.size, old.size) * 6 }
        if (again || now() - otherAt > QUIET_MS || close(loud) || NAME in Rules.norm(text)) return true
        otherAt = now()
        held.addLast(otherAt to words)
        loud?.let { keep(others, it) }
        return false
    }

    /**
     * As loud as the user and not as the room. Only while it waits, and only when the two clearly differ: a user who speaks from
     * further away, or a television beside the phone, gives no answer here.
     */
    private fun close(loud: Double?): Boolean {
        if (loud == null || mine.size < 2 || others.size < 3) return false
        val user = mine.sorted()[mine.size * 3 / 4] // a few of them were the room, answered by mistake
        val room = others.sorted()[others.size / 2]
        // A little below the middle: words of the television in the same sentence make it softer.
        return user >= room * DIFFER && loud >= room * (user / room).pow(0.4)
    }

    /** The model said nothing and did nothing. True when the session begins to wait and the user should know. */
    @Synchronized
    fun silent(loud: Double?): Boolean {
        if (askedAt.let { it != null && now() - it <= ANSWER_MS }) return false
        loud?.let { keep(others, it) }
        otherAt = now()
        if (waiting) return false
        silent.addLast(now())
        val before = roomAt
        if (recent() < if (before != null && now() - before <= KNOWN_MS) AGAIN else FIRST) return false
        waiting = true
        roomAt = now()
        if (toldAt.let { it != null && now() - it <= KNOWN_MS }) return false
        toldAt = now()
        return true
    }

    /** A real answer or an action. [asks]: Jusvoq wants to know something, so the next words are for it. */
    @Synchronized
    fun answered(loud: Double?, asks: Boolean) {
        attention(loud)
        askedAt = if (asks) now() else null
    }

    /** The user tapped, typed or asked for something the phone understands by itself. */
    @Synchronized
    fun attention(loud: Double? = null) {
        loud?.let { keep(mine, it) }
        waiting = false
        silent.clear()
        held.clear()
    }

    private fun keep(all: ArrayDeque<Double>, loud: Double) {
        all.addLast(loud)
        if (all.size > 7) all.removeFirst()
    }

    private fun recent(): Int {
        while (silent.isNotEmpty() && now() - silent.first() > ROW_MS) silent.removeFirst()
        return silent.size
    }

    companion object {
        /** Silent answers in a row: no more early requests, the first wait, and every later one in a room known for other voices. */
        const val NO_EARLY = 2
        const val FIRST = 6
        const val AGAIN = 3
        const val KNOWN_MS = 10 * 60_000L
        const val ROW_MS = 90_000L
        /** After a pause this long the next sentence gets a chance. The television may be off. */
        const val QUIET_MS = 20_000L
        const val REPEAT_MS = 30_000L
        const val ANSWER_MS = 30_000L
        const val DIFFER = 1.6
        private const val NAME = "jusvoq"

        val WAITS = Said("I hear other voices, so I'm waiting. Say it again or tap the island.", "أسمع أصوات ثانية، فأنا أنتظر. قلها مرة ثانية أو اضغط الشريط.")
    }
}
