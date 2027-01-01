package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Issue #75. Somebody talks over a reply on a speaker, and the reply in the microphone is never taken for somebody. Synthetic sound. */
class InterruptTest {
    /** The rule before, to compare. */
    private class Before(private val reply: ReplySound) {
        private var voiced = 0; private var gap = 0; private var learned = 0; private var share = 0.0; private var burst = 0.0
        fun hear(level: Double, at: Long): Boolean {
            val own = reply.near(at) ?: return false
            val ratio = if (own < 200) 0.0 else level / own
            if (learned < 25) { if (own >= 200) learned++; share = maxOf(share, ratio); return false }
            val voice = level > maxOf(500.0, own * share * 2.5)
            if (voice) burst = maxOf(burst, ratio) else if (own >= 200) share = maxOf(share * 0.99, ratio)
            if (voice) { voiced++; gap = 0 } else if (voiced > 0 && ++gap > 2) { voiced = 0; gap = 0 }
            if (voiced == 0) { share = maxOf(share, burst); burst = 0.0 }
            return voiced >= 10
        }
    }

    private companion object {
        /** Loudness of each 40 ms: syllables that swell and fall, gaps between words, pauses between phrases. English has silent consonants inside its words. */
        fun speech(random: Random, pieces: Int, loud: Double, arabic: Boolean) = buildList {
            while (size < pieces) {
                repeat(random.nextInt(3, 8)) {
                    val word = random.nextDouble(0.5, 1.3)
                    repeat(random.nextInt(1, if (arabic) 5 else 4)) {
                        val long = random.nextInt(3, 7)
                        val top = loud * word * random.nextDouble(0.6, 1.1)
                        for (i in 0 until long) add(top * (0.25 + 0.75 * sin(PI * (i + 0.5) / long)))
                        if (!arabic && random.nextDouble() < 0.35) repeat(random.nextInt(1, 3)) { add(loud * 0.05) }
                    }
                    repeat(random.nextInt(0, if (arabic) 3 else 5)) { add(loud * 0.02) }
                }
                repeat(random.nextInt(5, 13)) { add(20.0) }
            }
        }.take(pieces)

        fun sound(loud: Double) = ByteArray(1280).also { val v = loud.toInt(); for (i in it.indices step 2) { it[i] = v.toByte(); it[i + 1] = (v shr 8).toByte() } }
    }

    private class Try(val stop: Int?, val at: Int)

    /**
     * One reply of 12 s. [echo] of it comes back, [change] times as much from some moment on: at once, slowly, or back and forth.
     * [tails]: how much is left of a sound after 40 ms, 0.7 in a room with hard walls and 0.85 in a hall. [user]: how loud somebody talks for 1.8 s.
     */
    private fun live(seed: Int, echo: Double, change: Double, tails: List<Double>, user: Double?, arabic: Boolean, old: Boolean): Try {
        val random = Random(seed)
        var time = 0L
        val reply = ReplySound { time }
        reply.format(16_000, 1)
        val stretch = if (random.nextInt(3) == 0) 2 else 1
        val own = speech(random, 300, random.nextDouble(2500.0, 9000.0), random.nextBoolean()).flatMap { level -> List(stretch) { minOf(level, 30_000.0) } }.take(300)
        own.forEach { reply.add(sound(it)) }
        reply.reached(0)
        val late = random.nextInt(0, 10)
        val tail = tails.random(random)
        val kind = random.nextInt(3)
        val from = random.nextInt(30, 161)
        val talk = user?.let { speech(random, 45, it, arabic) }.orEmpty()
        val at = random.nextInt(90, 141)
        val ear = ReplyEar(reply)
        val before = Before(reply)
        var left = 0.0
        var drift = 1.0
        for (t in own.indices) {
            time = t * 40L
            val times = when { t < from -> 1.0; kind == 0 -> change; kind == 1 -> minOf(change, 1 + (change - 1) * (t - from) / 40); (t - from) / 25 % 2 == 0 -> change; else -> 1.0 }
            drift = (drift + random.nextDouble(-0.08, 0.08)).coerceIn(0.75, 1.3)
            left = maxOf(own.getOrElse(t - late) { 0.0 } * echo * times * drift * random.nextDouble(0.8, 1.2), left * tail)
            val person = talk.getOrElse(t - at) { 0.0 }
            val level = minOf(30_000.0, sqrt(left * left + person * person + random.nextDouble(15.0, 60.0).let { it * it }))
            if (if (old) before.hear(level, time) else ear.hear(level, 30.0, time)) return Try(t, at)
        }
        return Try(null, at)
    }

    private val echoes = listOf(0.005, 0.02, 0.05, 0.1, 0.2, 0.5)
    private val room = listOf(0.5, 0.6, 0.7)

    @Test fun ourOwnReplyNeverStopsItself() {
        println("Interrupt: | echo | change | stops itself, of 3000 | in a hall |")
        for (echo in echoes) for (change in listOf(1.0, 2.0, 4.0)) {
            fun count(tails: List<Double>, old: Boolean) = (1..3000).toList().parallelStream().filter { live(it, echo, change, tails, null, false, old).stop != null }.count()
            val (after, hall) = count(room, false) to count(listOf(0.85), false)
            val hallBefore = count(listOf(0.85), true)
            println("Interrupt: | $echo | $change | ${count(room, true)} → $after | $hallBefore → $hall |")
            assertEquals("$echo $change", 0L, after)
            assertTrue("$echo $change hall $hall", hall * 5 <= hallBefore)
        }
    }

    @Test fun aPersonIsHeardMoreOften() {
        println("Interrupt: | echo | loudness | missed English | missed Arabic | time to stop |")
        for (echo in echoes) for (user in listOf(1000.0, 2000.0, 4000.0)) {
            fun run(arabic: Boolean, old: Boolean): Pair<Int, Double> {
                val all = (1..1000).toList().parallelStream().map { live(it, echo, 1.0, room, user, arabic, old) }.toList().filter { it.stop == null || it.stop >= it.at }
                val heard = all.filter { it.stop != null }
                return 100 * (all.size - heard.size) / all.size to if (heard.isEmpty()) 0.0 else heard.sumOf { it.stop!! - it.at } * 0.04 / heard.size
            }
            val (english, arabic) = (run(false, true) to run(false, false)) to (run(true, true) to run(true, false))
            println("Interrupt: | $echo | $user | ${english.first.first} → ${english.second.first} %% | ${arabic.first.first} → ${arabic.second.first} %% | %.2f → %.2f s |".format(java.util.Locale.ROOT, english.first.second, english.second.second))
            if (echo <= 0.02 && user >= 4000) assertTrue(english.second.first <= 5 && arabic.second.first <= 5)
        }
    }
}
