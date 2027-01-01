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

    /** Someone goes on in just the moment in which a reply starts. A piece is always being recorded then. */
    @Test fun aWordThatBeginsWhileTheReplyStartsKeepsItsFirstSound() {
        for (sameMicrophone in listOf(true, false)) {
            gate.open()
            gate.arm()
            hear(20, 30)
            val soft = hear(140, 1) // too soft to count as a voice yet
            val running = gate.epoch
            val before = gate.moment()
            assertEquals(VoiceGate.BEFORE, before.size)
            gate.pause()
            gate.open(goingOn = sameMicrophone)
            gate.guard(ReplyEar(null), before)
            val recorded = hear(3000, 1, epoch = running)
            val words = hear(3000, 8)
            assertTrue(gate.talkedOver)
            val pipe = Pipe()
            gate.attach(pipe)
            hear(3000, 1)
            val expected = soft + (if (sameMicrophone) recorded else emptyList()) + words
            val at = pipe.got.indexOfFirst { it === soft.single() }
            assertTrue(at >= 0)
            expected.forEachIndexed { i, piece -> assertSame("$sameMicrophone $i", piece, pipe.got[at + i]) }
            gate.pause()
        }
        gate.open()
        gate.arm()
        hear(20, 5)
        gate.pause()
        assertEquals("nothing is kept once listening stopped", 0, gate.moment().size)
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

    // ---- the end of a sentence, judged by its partial words ----

    /** Someone says a sentence whose last partial words arrive [late] pieces after the voice. Then it is quiet. */
    private fun say(silence: Int?, late: Int = 3): Pipe {
        gate.open()
        val pipe = Pipe()
        gate.attach(pipe)
        hear(20, 10); hear(3000, 20); hear(20, late)
        silence?.let(gate::words)
        return pipe
    }

    private fun quietUntilTheEnd(pipe: Pipe, already: Int): Int {
        var pieces = already
        while (!pipe.finished) { hear(20, 1); pieces++; check(pieces < 500) }
        return pieces
    }

    @Test fun theWordsDecideHowLongTheSilenceMustBe() {
        for ((words, pieces) in listOf(
            "افتح واتساب" to 12, "open WhatsApp" to 12, "كم الساعة" to 19, "turn on the flashlight" to 12,
            "وين ألقى شريط السطوع" to 19, "find the brightness slider" to 19,
            "افتح واتساب و" to 38, "open WhatsApp and" to 38, "اتصل على محمد" to 38, "timer for twenty" to 38,
        )) {
            gate.pause()
            val pipe = say(SentenceEnd.after(words, AppNames(listOf("WhatsApp" to "com.whatsapp"))))
            assertEquals(words, pieces, quietUntilTheEnd(pipe, 3))
        }
    }

    @Test fun withoutWordsTheOldRuleStays() = assertEquals(VoiceGate.SENTENCE_END, quietUntilTheEnd(say(null), 3))

    @Test fun changingWordsAreNotTrusted() {
        val pipe = say(SentenceEnd.COMPLETE)
        // Every change starts the wait for stable words again.
        repeat(4) { hear(20, 7); assertFalse(pipe.finished); gate.words(SentenceEnd.COMPLETE) }
        assertEquals("the old limit still holds", VoiceGate.SENTENCE_END, quietUntilTheEnd(pipe, 31))
    }

    @Test fun lateWordsMustBeStableToo() {
        val pipe = say(SentenceEnd.COMPLETE, late = 10)
        assertEquals("10 pieces, then 350 ms without a change", 19, quietUntilTheEnd(pipe, 10))
    }

    @Test fun wordsFromBeforeMoreSpeechDoNotEndTheSentence() {
        gate.open()
        val pipe = Pipe()
        gate.attach(pipe)
        hear(3000, 20)
        gate.words(SentenceEnd.COMPLETE) // "open WhatsApp", while the user already says more
        hear(3000, 20)
        assertEquals(VoiceGate.SENTENCE_END, quietUntilTheEnd(pipe, 0))
    }

    @Test fun aRecognizerThatHasNotReadTheVoiceYetGetsMoreTime() {
        gate.open()
        val pipe = Pipe(reads = false)
        gate.attach(pipe)
        hear(3000, 10)
        gate.words(SentenceEnd.COMPLETE)
        assertEquals(VoiceGate.SENTENCE_END, quietUntilTheEnd(pipe, 0))
    }

    @Test fun aShortPauseInsideASentenceStartsTheSilenceAgain() {
        val pipe = say(SentenceEnd.SETTLED)
        hear(20, 14)
        assertFalse(pipe.finished)
        hear(3000, 10)
        gate.words(SentenceEnd.SETTLED)
        assertEquals(SentenceEnd.SETTLED, quietUntilTheEnd(pipe, 0))
    }

    @Test fun theWordsOfOneSentenceDoNotShortenTheNext() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        gate.end(words = true)
        val next = Pipe()
        gate.attach(next)
        hear(3000, 20)
        assertEquals(VoiceGate.SENTENCE_END, quietUntilTheEnd(next, 0))
    }

    @Test fun someoneWhoGoesOnIsNoticedAndNothingOfItIsLost() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        assertTrue(gate.mayGoOn)
        assertFalse(gate.goesOn)
        val pause = hear(20, 5)
        val rest = hear(3000, 20)
        assertTrue(gate.goesOn)
        gate.end(words = true) // the first words are final
        assertTrue("its words are still to come", gate.goesOn)
        assertTrue(gate.arm())
        val next = Pipe()
        gate.attach(next)
        val live = hear(20, 1)
        val expected = pause + rest + live
        assertEquals(expected.size, next.got.size)
        expected.zip(next.got).forEach { (a, b) -> assertSame(a, b) }
        quietUntilTheEnd(next, 1)
        assertTrue(gate.goesOn)
        gate.end(words = true)
        assertFalse(gate.goesOn)
    }

    /** The recognizer ends "open the" by itself while "settings" has already begun. */
    @Test fun aVoiceThatCameBackBeforeTheRecognizerEndedGoesToTheNextCycle() {
        gate.open()
        gate.attach(Pipe())
        hear(3000, 12); val stopped = time
        hear(20, 22)
        val begun = hear(3000, 6)
        gate.finish()
        assertEquals("The pause is no part of the sentence", stopped, gate.sound()?.last)
        val rest = hear(3000, 10)
        gate.end(words = true)
        assertTrue(gate.goesOn)
        assertTrue("Someone is already talking", gate.arm())
        val pipe = Pipe()
        gate.attach(pipe)
        val live = hear(3000, 1)
        assertEquals((begun + rest + live).size, pipe.got.size)
        (begun + rest + live).zip(pipe.got).forEach { (a, b) -> assertSame(a, b) }
    }

    @Test fun soundTheRecognizerAlreadyUsedIsNotHandedOverTwice() {
        val cases = listOf(Triple(VoiceGate.PAUSE - 1, 6, 0), Triple(22, 6, VoiceGate.PAUSE), Triple(22, VoiceGate.BACK + 1, 0))
        for ((pause, more, after) in cases) {
            gate.pause(); gate.open()
            gate.attach(Pipe())
            hear(3000, 12); hear(20, pause); hear(3000, more); hear(20, after)
            gate.finish()
            gate.end(words = true)
            assertFalse("pause $pause", gate.arm())
            val pipe = Pipe()
            gate.attach(pipe)
            assertEquals(1, hear(20, 1).size)
            assertEquals("pause $pause", 1, pipe.got.size)
        }
    }

    @Test fun silenceOrAKnockAfterTheEndIsNotMoreSpeech() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        hear(20, 3); hear(3000, 2)
        assertFalse(gate.goesOn)
        hear(20, VoiceGate.SENTENCE_END)
        assertFalse(gate.mayGoOn)
        hear(3000, 20)
        assertFalse("after the old limit it is a new request", gate.goesOn)
    }

    @Test fun aSentenceThatEndedAfterTheLongWaitLeavesNoGap() {
        quietUntilTheEnd(say(null), 3)
        assertFalse(gate.mayGoOn)
    }

    @Test fun finalWordsThatSoundCompleteLetAReplyStartSooner() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        gate.judged(SentenceEnd.SETTLED)
        gate.end(words = true)
        hear(20, 6)
        assertTrue(gate.tooSoon)
        hear(20, 1)
        assertFalse(gate.tooSoon)
        assertTrue("hanging up still waits longer", gate.mayGoOn)
        hear(3000, 1); hear(20, SentenceEnd.SETTLED)
        assertTrue("any sound after the sentence takes that back", gate.tooSoon)
        hear(20, VoiceGate.SENTENCE_END)
        assertFalse(gate.tooSoon)
    }

    @Test fun theJudgementOfOneSentenceDoesNotShortenTheNext() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        gate.judged(SentenceEnd.SETTLED)
        gate.end(words = true)
        hear(20, 40)
        gate.attach(Pipe())
        hear(3000, 20); hear(20, 25)
        gate.finish()
        assertTrue(gate.tooSoon)
    }

    @Test fun aRecognizerThatFailsDoesNotTakeTheFirstWordsWithIt() {
        gate.open()
        gate.arm()
        hear(20, 30)
        val first = hear(3000, 10)
        gate.attach(Pipe())
        val rest = hear(3000, 15)
        gate.end(words = false, failed = true)
        assertTrue("someone is already talking", gate.arm())
        val more = hear(3000, 5)
        val next = Pipe()
        gate.attach(next)
        val live = hear(3000, 1)
        val all = first + rest + more + live
        assertEquals(all, next.got.takeLast(all.size))
        assertEquals("and the moment before the voice", VoiceGate.BEFORE - 1, next.got.size - all.size)
    }

    @Test fun aFailureIsNotTakenForNoiseAndAnOldSentenceIsNotRepeated() {
        gate.open()
        gate.attach(Pipe())
        hear(3000, 40)
        gate.end(words = false, failed = true)
        gate.pause(); gate.open(); gate.arm()
        val before = asked
        hear(500, 3)
        assertEquals("a soft voice is still heard", before + 1, asked)
        gate.attach(Pipe())
        hear(3000, 10); hear(20, 30)
        gate.finish()
        time += VoiceGate.AGAIN_MS
        gate.end(words = false, failed = true)
        assertFalse("nobody waits for it any more", gate.arm())
    }

    @Test fun aRecognizerThatGivesUpJustAsSomebodyBeginsLosesNothing() {
        for (noticed in listOf(true, false)) {
            gate.pause(); gate.open()
            gate.attach(Pipe()) // started before anybody speaks
            hear(20, 100)
            val first = hear(3000, 5)
            if (noticed) gate.finish()
            val rest = hear(3000, 3)
            gate.end(words = false)
            assertTrue("someone is already talking", gate.arm())
            val next = Pipe()
            gate.attach(next)
            val more = hear(3000, 20)
            val all = first + rest + more
            assertEquals(all, next.got.takeLast(all.size))
            assertEquals("without the long silence before it", VoiceGate.BEFORE, next.got.size - all.size)
            gate.end(words = true)
            gate.pause(); gate.open(); gate.arm()
            val before = asked
            hear(500, 3)
            assertEquals("the voice was not taken for the noise of the room", before + 1, asked)
        }
    }

    @Test fun aVoiceThatWasHeardForLongIsNotRepeated() {
        gate.open()
        gate.attach(Pipe())
        hear(3000, 60)
        gate.end(words = false)
        val next = Pipe()
        gate.attach(next)
        hear(20, 1)
        assertTrue("${next.got.size}", next.got.size <= VoiceGate.BEFORE + 1)
    }

    @Test fun silenceOrWordsGiveNothingBack() {
        for (words in listOf(true, false)) {
            gate.pause(); gate.open()
            gate.attach(Pipe())
            hear(3000, 20); hear(20, 20)
            gate.finish()
            gate.end(words)
            assertFalse(gate.arm())
        }
    }

    @Test fun aSentenceNobodyWaitsForIsForgotten() {
        gate.open()
        gate.attach(Pipe())
        hear(3000, 20)
        gate.end(words = false, failed = true)
        gate.forget()
        assertFalse(gate.arm())
        val next = Pipe()
        gate.attach(next)
        hear(20, 1)
        assertEquals(1, next.got.size)
    }

    @Test fun theVoiceOfASentenceIsMeasuredFromItsFirstPiece() {
        assertNull(gate.voice())
        gate.open()
        gate.arm()
        hear(20, 30); hear(3000, 10)
        gate.attach(Pipe())
        hear(1000, 10); hear(20, 10)
        val voice = checkNotNull(gate.voice())
        assertEquals(20, voice.loud)
        assertEquals(0.5, voice.variation, 0.02)
    }

    @Test fun theRecognizerHasHeardAllOnlyInSilenceAndWhenItReadEverything() {
        assertNull("its own microphone", gate.heardOut())
        val pipe = say(null, late = VoiceGate.HEARD_OUT - 1)
        assertEquals(false, gate.heardOut())
        hear(20, 1)
        assertEquals(true, gate.heardOut())
        pipe.reads = false
        assertEquals(false, gate.heardOut())
        gate.finish()
        assertEquals(true, gate.heardOut())
    }

    @Test fun pauseForgetsSomeoneWhoGoesOn() {
        quietUntilTheEnd(say(SentenceEnd.COMPLETE), 3)
        hear(3000, 10)
        assertTrue(gate.goesOn)
        gate.pause()
        assertFalse(gate.mayGoOn)
    }

    @Test fun theLastSoundAndTheEndAreTimed() {
        val pipe = say(SentenceEnd.COMPLETE)
        val last = time - 3 * 40
        assertNull(checkNotNull(gate.sound()).ended)
        quietUntilTheEnd(pipe, 3)
        hear(3000, 10) // later sound belongs to the next sentence
        val sound = checkNotNull(gate.sound())
        assertEquals(last, sound.last)
        assertEquals(last + 12 * 40, sound.ended)
        gate.end(words = true)
        assertNull(gate.sound())
    }
}
