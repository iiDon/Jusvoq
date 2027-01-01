package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Issue #75. The echo of our own voice, remembered from one session to the next. */
class EchoBookTest {
    private fun sound(loud: Int) = ByteArray(1280).also { for (i in it.indices step 2) { it[i] = loud.toByte(); it[i + 1] = (loud shr 8).toByte() } }

    /** A first reply, read 0.8 s after the user's last word. The microphone hears [echo] of it, [late] pieces later. True when it stops itself. */
    private fun stopsItself(echo: Double, known: ReplyEar.Echo, seed: Int, late: Int, settles: Boolean): Boolean {
        val random = Random(seed)
        var time = 1_000L
        var stops = 0
        val gate = VoiceGate({ time }, { stops++ }, {}, {}, {})
        val reply = ReplySound { time }
        reply.format(16_000, 1)
        val levels = buildList {
            while (size < 60) {
                val word = random.nextInt(1500, 9000)
                repeat(random.nextInt(4, 12)) { add((word * random.nextDouble(0.5, 1.0)).toInt()) }
                repeat(random.nextInt(0, 6)) { add(20) }
            }
        }
        levels.forEach { reply.add(sound(it)) }
        gate.open()
        gate.guard(ReplyEar(reply, known, time + 1_200))
        reply.reached(0)
        for (i in 0 until 50) {
            time += 40
            // An echo canceller needs a moment before it works as well as it can.
            val now = echo * (if (settles) 1.0 - 0.6 * minOf(1.0, i / 15.0) else 1.0) * random.nextDouble(0.8, 1.2)
            gate.hear(sound(maxOf(20, minOf(30_000, (levels.getOrElse(i - late) { 0 } * now).toInt()))), gate.epoch)
        }
        return stops > 0
    }

    private val echoes = listOf(0.005, 0.02, 0.05, 0.1, 0.2, 0.5)
    private fun share(echo: Double, times: Double, margin: Double): Double {
        val n = 300
        return 100.0 * (1..n).count { seed -> stopsItself(echo, ReplyEar.Echo(echo / times, 9000.0, margin), seed, seed % 8, seed % 2 == 0) } / n
    }

    @Test fun aFirstReplyDoesNotStopItselfWithARememberedEcho() {
        println("Echo: the real one is | " + echoes.joinToString(" | ") { "${it * 100} %" })
        for (times in listOf(1.0, 2.0, 4.0, 8.0)) {
            val all = echoes.map { share(it, times, ReplyEar.OLD_MARGIN) }
            println("Echo: remembered too low by $times | " + all.joinToString(" | ") { "%.1f %%".format(java.util.Locale.ROOT, it) })
            if (times <= 4) assertTrue("$times $all", all.all { it == 0.0 }) else assertTrue("$all", all.all { it <= 1.0 })
        }
        // With the margin of this session's own echo it would happen.
        assertTrue(echoes.any { share(it, 4.0, ReplyEar.FIRST_MARGIN + 0.001) > 0 })
    }

    // ---- the book ----

    private class Store(var text: String? = null) : WayStore {
        override fun read() = text
        override fun write(text: String?) { this.text = text }
    }

    private var clock = 1_000_000L
    private val store = Store()
    private fun book(build: String = "a") = EchoBook(store, build, now = { clock })
    private fun place(name: String, volume: Int = 8, type: Int = 2, id: Int = 1) = SoundPlace.of(listOf(Triple(type, name, id)), volume)
    private val phone = place("Phone")
    private fun echo(share: Double = 0.02) = ReplyEar.Echo(share, 9000.0)

    @Test fun theNextSessionKnowsTheEchoAndTrustsItLess() {
        Echoes(book()).learned(phone, echo())
        val next = Echoes(book())
        val known = checkNotNull(next.of(place("Phone", id = 7)))
        assertEquals(0.02, known.share, 1e-9)
        assertEquals("a voice has to be louder than with this session's own", 2 * echo().level, known.level, 1e-6)
        next.learned(phone, echo(0.03))
        assertEquals("the first reply corrects it at once", ReplyEar.FIRST_MARGIN, checkNotNull(next.of(phone)).margin, 0.0)
        assertEquals(0.03, checkNotNull(next.of(phone)).share, 1e-9)
        assertEquals(0.03, checkNotNull(book().find(phone)).share, 1e-9)
        next.learned(phone, echo(0.001))
        assertEquals("a much smaller one is believed slowly", 0.015, checkNotNull(book().find(phone)).share, 1e-9)
    }

    @Test fun onlyTheSamePhoneBuildAMonthAndAFewPlacesCount() {
        book().learned(phone, echo())
        assertNull("after an update", book("b").find(phone))
        clock += EchoBook.AGE_MS
        assertNotNull(book().find(phone))
        clock++
        assertNull(book().find(phone))
        for (i in 1..20) { clock++; book().learned(place("Speaker $i"), echo()) }
        assertNull(book().find(place("Speaker 12")))
        for (i in 13..20) assertNotNull("$i", book().find(place("Speaker $i")))
    }

    @Test fun aLouderStepCountsForAQuieterOneAndNeverTheOtherWayRound() {
        book().learned(place("Phone", 10), echo(0.05))
        book().learned(place("Phone", 12), echo(0.09))
        assertEquals("the closest one", 0.05, checkNotNull(book().find(place("Phone", 7))).share, 1e-9)
        assertEquals(0.09, checkNotNull(book().find(place("Phone", 11))).share, 1e-9)
        assertNull(book().find(place("Phone", 13)))
        assertNull("this session's own echo does not move to another step", Echoes(null).also { it.learned(phone, echo()) }.of(place("Phone", 7)))
    }

    @Test fun anOutputWithoutANameOfItsOwnIsNotRemembered() {
        val nameless = place("", type = 8)
        val session = Echoes(book())
        session.learned(nameless, echo())
        assertNotNull("this session knows its connection", session.of(nameless))
        assertNull(store.text)
        assertNull(Echoes(book()).of(nameless))
    }

    @Test fun aReplyThatStoppedItselfEndsTheTrust() {
        book().learned(phone, echo())
        book().learned(place("Phone", 12), echo())
        book().learned(place("Car"), echo())
        val session = Echoes(book())
        assertNotNull(session.of(phone))
        session.fooled(phone)
        session.learned(phone, echo())
        for (volume in listOf(8, 12)) assertNull("the long wait for this session", session.of(place("Phone", volume)))
        assertNull("and nothing for the next", Echoes(book()).of(phone))
        assertNotNull(session.of(place("Car")))
    }

    @Test fun aPrivateSessionNeitherReadsNorWrites() {
        book().learned(phone, echo())
        val before = store.text
        val private = Echoes(null)
        assertNull(private.of(phone))
        private.learned(place("Car"), echo())
        private.fooled(phone)
        assertEquals(before, store.text)
    }

    @Test fun onlyNumbersAndFingerprintsAreKeptAndClearingDeletesThem() {
        book().learned(place("Sara's headphones"), echo())
        assertFalse(store.text!!.contains("Sara") || store.text!!.contains("headphones"))
        book().clear()
        assertNull(store.text)
        for (broken in listOf("", "{}", "[1]", "{\"build\":\"a\",\"echoes\":[{\"place\":\"x\"}]}", "{\"build\":\"a\",\"echoes\":[{\"place\":\"${phone.name}\",\"volume\":8,\"share\":-1,\"loudest\":9000,\"at\":1000000}]}")) {
            store.text = broken
            assertNull(broken, book().find(phone))
        }
        book().learned(phone, ReplyEar.Echo(Double.NaN, 9000.0))
        assertNull(book().find(phone))
    }

    // ---- classic Bluetooth ----

    /** Android calls headphones and loudspeakers the same there. */
    @Test fun bluetoothHeadphonesGetTheShortWaitAndALoudSpeakerDoesNotInheritIt() {
        val a2dp = 8
        fun learn(comesBack: Double): ReplyEar.Echo {
            var time = 0L
            val reply = ReplySound { time }
            reply.format(16_000, 1)
            val random = Random(5)
            val levels = List(60) { random.nextInt(1500, 9000) }.onEach { reply.add(sound(it)) }
            reply.reached(0)
            val ear = ReplyEar(reply)
            for (level in levels) { time += 40; assertFalse(ear.hear(maxOf(random.nextDouble(20.0, 60.0), level * comesBack), 30.0, time)) }
            return checkNotNull(ear.learnedEcho)
        }
        /** Somebody asks with this loudness. */
        fun heard(echo: ReplyEar.Echo?, loud: Int): Boolean {
            val gate = VoiceGate({ 0L }, {}, {}, {}, {})
            gate.open()
            repeat(40) { gate.hear(sound(30), gate.epoch) }
            gate.attach(object : VoiceGate.Sink {
                override fun offer(pcm: ByteArray) = true
                override fun unread() = 0
                override fun finish() {}
                override fun close() {}
            })
            repeat(30) { gate.hear(sound(loud), gate.epoch) }
            return echo != null && gate.louderThan(echo.level)
        }
        val (headphones, speaker) = place("Buds", type = a2dp) to place("Boom", type = a2dp)
        val quiet = learn(0.0)
        assertTrue("${quiet.share}", quiet.share < 0.02)
        Echoes(book()).learned(headphones, quiet)
        val next = Echoes(book())
        assertTrue("from the first reply of the next session on", heard(next.of(headphones), 2500))
        assertNull("another device", next.of(speaker))
        assertNull("the phone itself", next.of(place("Buds", type = 2)))
        Echoes(book()).learned(speaker, learn(0.4))
        assertFalse("its echo is louder than the user", heard(Echoes(book()).of(speaker), 2500))
        assertTrue("and the headphones keep theirs", heard(Echoes(book()).of(headphones), 2500))
    }
}
