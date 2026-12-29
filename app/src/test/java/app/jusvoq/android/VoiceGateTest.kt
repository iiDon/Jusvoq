package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #11. Silence must never start a recognizer, and the first words must reach it. */
class VoiceGateTest {
    private class Pipe(var reads: Boolean = true, val room: Int = Int.MAX_VALUE) : VoiceGate.Sink {
        val got = mutableListOf<ByteArray>()
        var finished = false
        var closed = false
        override fun offer(pcm: ByteArray) = (reads || got.size < room).also { if (it) got.add(pcm) }
        override fun unread() = if (reads) 0 else got.sumOf { it.size }
        override fun finish() { finished = true }
        override fun close() { finished = true; closed = true }
    }

    private var time = 0L
    private var asked = 0
    private var ignored = 0
    private var finished = 0
    private var level = 0f
    private val gate = VoiceGate({ time }, { asked++ }, { ignored++ }, { finished++ }, { level = it })

    private fun sound(loud: Int) = ByteArray(1280).also {
        for (i in it.indices step 2) { it[i] = loud.toByte(); it[i + 1] = (loud shr 8).toByte() }
    }

    private fun hear(loud: Int, pieces: Int, epoch: Long = gate.epoch) =
        List(pieces) { sound(loud).also { time += 40; gate.hear(it, epoch) } }

    @Test fun silenceNeverAsksForARecognizer() {
        gate.open()
        assertFalse(gate.arm())
        hear(20, 5000)
        hear(90, 5000)
        assertEquals(0, asked)
    }

    @Test fun aVoiceAsksOnceAndTheMomentBeforeItIsHandedOverInOrder() {
        gate.open()
        gate.arm()
        val before = hear(20, 100)
        val words = hear(3000, 10)
        assertEquals(1, asked)
        val pipe = Pipe()
        assertTrue(gate.arm())
        gate.attach(pipe)
        val live = hear(3000, 1)
        val expected = before.takeLast(VoiceGate.BEFORE - 1) + words + live
        assertEquals(expected.size, pipe.got.size)
        expected.zip(pipe.got).forEach { (a, b) -> assertSame(a, b) }
        assertEquals(1, asked)
    }

    @Test fun aShortClickIsNotAVoice() {
        gate.open()
        gate.arm()
        hear(20, 50); hear(3000, 1); hear(20, 50)
        assertEquals(0, asked)
    }

    @Test fun wordsSpokenBetweenTwoCyclesWaitForTheNextOne() {
        gate.open()
        gate.attach(Pipe())
        hear(3000, 20)
        gate.finish()
        val next = hear(3000, 20)
        assertNotNull(gate.end(words = true))
        assertTrue("Someone is already talking", gate.arm())
        val pipe = Pipe()
        gate.attach(pipe)
        val live = hear(3000, 1)
        assertEquals((next + live).size, pipe.got.size)
        assertSame(next.first(), pipe.got.first())
    }

    @Test fun pauseStopsTheSoundAtOnceAndForgetsIt() {
        gate.open()
        val pipe = Pipe()
        gate.attach(pipe)
        hear(3000, 10)
        val old = gate.epoch
        gate.pause()
        assertTrue(pipe.closed)
        assertFalse(gate.attached)
        level = 0f
        hear(3000, 10)
        assertEquals(10, pipe.got.size)
        assertEquals(0f, level, 0f)
        gate.open()
        hear(3000, 10, old) // recorded before listening started again
        assertFalse(gate.arm())
        val fresh = Pipe()
        gate.attach(fresh)
        val now = hear(20, 1)
        assertEquals(1, fresh.got.size)
        assertSame(now.first(), fresh.got.first())
    }

    @Test fun aRecognizerStartedWhilePausedGetsNoSound() {
        val pipe = Pipe()
        gate.attach(pipe)
        assertTrue(pipe.closed)
        assertFalse(gate.attached)
        assertNull(gate.end(words = false))
    }

    @Test fun theSoundEndsAfterTheSentenceAndNotDuringAShortPause() {
        gate.open()
        val pipe = Pipe()
        gate.attach(pipe)
        hear(20, 10); hear(3000, 20); hear(20, VoiceGate.SENTENCE_END - 1)
        assertFalse(pipe.finished)
        hear(3000, 5); hear(20, VoiceGate.SENTENCE_END)
        assertTrue(pipe.finished)
        assertFalse("Still readable until the cycle ends", pipe.closed)
        assertEquals(1, finished)
        val ended = checkNotNull(gate.end(words = true))
        assertEquals(true, ended.taken)
        assertTrue(ended.voiced)
        assertTrue(pipe.closed)
    }

    @Test fun aServiceThatListensButReadsNothingIsNoticed() {
        gate.open()
        gate.attach(Pipe(reads = false, room = 50))
        hear(20, 40)
        assertEquals("It has not started yet", 0, ignored)
        gate.ready()
        hear(20, 40)
        assertEquals(0, ignored)
        hear(20, 40)
        assertEquals(1, ignored)
        assertTrue(gate.ignored())
        assertEquals(false, checkNotNull(gate.end(words = false)).taken)
    }

    @Test fun aServiceThatReadsLateOrStopsReadingIsNotCalledIgnoring() {
        gate.open()
        val pipe = Pipe(reads = false)
        gate.attach(pipe)
        gate.ready()
        hear(20, 20)
        pipe.reads = true
        hear(20, 1)
        pipe.reads = false
        hear(20, 100)
        assertEquals(0, ignored)
        assertEquals(true, checkNotNull(gate.end(words = false)).taken)
    }

    @Test fun noSoundYetSaysNothingAboutTheService() {
        gate.open()
        gate.attach(Pipe(reads = false))
        assertNull(checkNotNull(gate.end(words = false)).taken)
    }

    @Test fun steadyNoiseWithoutWordsStopsAskingAndAVoiceAboveItStillDoes() {
        gate.open()
        gate.arm()
        hear(20, 20); hear(500, 5)
        assertEquals(1, asked)
        gate.attach(Pipe())
        hear(500, 100)
        gate.end(words = false)
        assertFalse(gate.arm())
        hear(500, 500)
        assertEquals(1, asked)
        hear(3000, 3)
        assertEquals(2, asked)
    }

    @Test fun waitingSoundIsLimited() {
        gate.open()
        hear(3000, 2000)
        val pipe = Pipe()
        gate.attach(pipe)
        hear(3000, 1)
        assertEquals(VoiceGate.WAITING + 1, pipe.got.size)
    }
}
