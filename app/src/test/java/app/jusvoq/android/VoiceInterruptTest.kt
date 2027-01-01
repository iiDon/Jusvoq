package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Issues #7 and #11. A person can stop a spoken reply, and the reply can never stop or answer itself. */
class VoiceInterruptTest {
    private class Pipe : VoiceGate.Sink {
        val got = mutableListOf<ByteArray>()
        override fun offer(pcm: ByteArray) = got.add(pcm)
        override fun unread() = 0
        override fun finish() {}
        override fun close() {}
    }

    /** One reply in a room. [echo] is how much of it the microphone hears, [late] by how many pieces of 40 ms. */
    private class Room(private val echo: Double, private val late: Int = 2, headset: Boolean = false, seed: Int = 1, pace: Double = 1.0, learned: Boolean = false) {
        var time = 1_000L
        var stops = 0
        val gate = VoiceGate({ time }, { stops++ }, {}, {}, {})
        private val random = Random(seed)
        /** Words of different loudness with short pauses, like speech. */
        val reply = buildList {
            while (size < 500) {
                val word = random.nextInt(1500, 9000)
                repeat((random.nextInt(4, 12) / pace).toInt().coerceAtLeast(1)) { add((word * random.nextDouble(0.5, 1.0)).toInt()) }
                repeat((random.nextInt(0, 6) / pace).toInt()) { add(20) }
            }
        }
        private val known = ReplySound { time }
        private var at = 0

        init {
            known.format(16_000, 1)
            known.reached(0)
            gate.open()
            gate.guard(ReplyEar(known.takeUnless { headset }, ReplyEar.Echo(echo * 1.2, 9000.0).takeIf { learned }, time + 2_000))
        }

        fun play(pieces: Int, user: Int = 0): List<ByteArray> = List(pieces) {
            // The engine is about half a second ahead of the speaker.
            if (at == 0) reply.take(12).forEach { known.add(sound(it)) }
            reply.getOrNull(at + 12)?.let { known.add(sound(it)) }
            val heard = (reply.getOrElse(at - late) { 0 } * echo * random.nextDouble(0.8, 1.2)).toInt()
            at++
            time += 40
            sound(maxOf(heard, user, 20)).also { gate.hear(it, gate.epoch) }
        }
    }

    private fun words(text: String) = SpeechDraft.Prepared(text)

    @Test fun aVoiceStopsAReplyInAHeadsetAndItsFirstWordsAreKept() {
        val room = Room(echo = 0.0, headset = true)
        room.play(50)
        assertEquals(0, room.stops)
        val spoken = room.play(6, user = 2000)
        assertEquals(1, room.stops)
        assertTrue(room.gate.talkedOver)
        assertTrue("the recognizer starts at once", room.gate.arm())
        val pipe = Pipe()
        room.gate.attach(pipe)
        assertFalse(room.gate.talkedOver)
        val live = room.play(1, user = 2000)
        assertTrue(pipe.got.containsAll(spoken + live))
        assertSame("nothing is missing between them", spoken.first(), pipe.got[pipe.got.size - spoken.size - 1])
    }

    @Test fun onASpeakerTheRecognizerGetsTheUserAndNotTheReplyBeforeThem() {
        for (seed in 1..10) for (known in listOf(true, false)) {
            val room = Room(echo = 0.02, seed = seed, learned = known)
            val reply = room.play(if (known) 8 else 100)
            val user = room.play(if (known) ReplyEar.PRIVATE else ReplyEar.SPEAKER, user = 6000)
            assertEquals(1, room.stops)
            val pipe = Pipe()
            room.gate.attach(pipe)
            val live = room.play(1, user = 6000).single()
            assertEquals("every word of the user", user + live, pipe.got.takeLast(user.size + 1))
            val before = pipe.got.dropLast(user.size + 1)
            assertTrue("nothing of the reply but the moment of a first letter", before.dropLast(ReplyEar.ONSET).all { piece -> piece.all { it == 0.toByte() } })
            assertSame(reply.last(), before.last())
        }
    }

    @Test fun whatWasSaidBeforeTheReplyCouldBeHeardIsKept() {
        var time = 1_000L
        val gate = VoiceGate({ time }, {}, {}, {}, {})
        fun hear(loud: Int, pieces: Int) = List(pieces) { time += 40; sound(loud).also { gate.hear(it, gate.epoch) } }
        val known = ReplySound { time }
        known.format(16_000, 1)
        repeat(200) { known.add(sound(5000)) }
        gate.open()
        val before = List(4) { sound(900) }
        gate.guard(ReplyEar(known, ReplyEar.Echo(0.02, 5000.0), time + 2_000), before)
        val starting = hear(20, 3) // the engine takes a moment
        known.reached(0)
        val own = hear(100, 5)
        val user = hear(4000, ReplyEar.PRIVATE)
        assertTrue(gate.talkedOver)
        val pipe = Pipe()
        gate.attach(pipe)
        hear(4000, 1)
        assertEquals(before + starting, pipe.got.take(7))
        assertTrue(pipe.got.subList(7, 7 + own.size - ReplyEar.ONSET).all { piece -> piece.all { it == 0.toByte() } })
        assertEquals(user, pipe.got.drop(12).take(user.size))
    }

    @Test fun aSentenceWithGapsIsHandedOverFromItsFirstWord() {
        for (seed in 1..10) {
            val room = Room(echo = 0.02, seed = seed)
            room.play(100)
            val user = ArrayList<ByteArray>()
            // Short words with 0.2 s between them, longer in all than what is usually kept.
            while (room.stops == 0 && user.size < 60) { user += room.play(2, user = 6000); if (room.stops == 0) user += room.play(5) }
            assertEquals("seed $seed", 1, room.stops)
            assertTrue("${user.size}", user.size > ReplyEar.KEEP)
            val pipe = Pipe()
            room.gate.attach(pipe)
            room.play(1, user = 6000)
            assertTrue("the first word", pipe.got.any { it === user[0] } && pipe.got.any { it === user[1] })
        }
    }

    @Test fun aLatePartOfTheReplyDoesNotMakeItsBeginningUnheard() {
        var time = 0L
        val known = ReplySound { time }
        known.format(16_000, 1)
        repeat(5) { known.add(sound(5000)) }
        assertFalse(known.began(time))
        known.reached(0)
        time = 3_000
        known.format(16_000, 1, 1)
        known.reached(0, 1)
        assertTrue(known.began(40))
    }

    @Test fun aShortNoiseInAHeadsetStopsNothing() {
        val room = Room(echo = 0.0, headset = true)
        repeat(20) { room.play(3, user = 6000); room.play(10) }
        assertEquals(0, room.stops)
    }

    @Test fun theReplyNeverStopsItselfAtAnyEchoLevelOrDelay() {
        for (echo in listOf(0.0, 0.02, 0.1, 0.3, 0.6, 1.0, 2.0)) for (late in 0..8) for (seed in 1..10) {
            val room = Room(echo, late, seed = seed)
            room.play(520) // also a little past the end of the known sound
            assertEquals("echo $echo, late $late, seed $seed", 0, room.stops)
        }
    }

    @Test fun aFasterOrSlowerReplyIsNoDifferent() {
        for (speed in ReplySpeed.entries) for (seed in 1..10) {
            for (echo in listOf(0.02, 0.3, 1.0)) {
                val alone = Room(echo, seed = seed, pace = speed.factor.toDouble())
                alone.play(520)
                assertEquals("$speed, echo $echo, seed $seed", 0, alone.stops)
            }
            val room = Room(echo = 0.02, seed = seed, pace = speed.factor.toDouble())
            room.play(100)
            room.play(ReplyEar.SPEAKER + 2, user = 6000)
            assertEquals("$speed, seed $seed", 1, room.stops)
        }
    }

    @Test fun aClearVoiceStopsAReplyOnTheSpeakerWhenTheEchoIsLow() {
        for (echo in listOf(0.0, 0.02, 0.1)) for (seed in 1..10) {
            val room = Room(echo, seed = seed)
            room.play(100)
            room.play(ReplyEar.SPEAKER - 1, user = 6000)
            assertEquals("echo $echo: not long enough yet", 0, room.stops)
            room.play(3, user = 6000)
            assertEquals("echo $echo, seed $seed", 1, room.stops)
        }
    }

    @Test fun aVoiceNotLouderThanTheEchoIsMissedOnPurpose() {
        val room = Room(echo = 1.0)
        room.play(100)
        room.play(100, user = 3000)
        assertEquals(0, room.stops)
    }

    @Test fun aReplyWithUnknownSoundIsNeverInterruptedOnTheSpeaker() {
        var time = 0L
        var stops = 0
        val gate = VoiceGate({ time }, { stops++ }, {}, {}, {})
        gate.open()
        gate.guard(ReplyEar(ReplySound { time }))
        repeat(500) { time += 40; gate.hear(sound(8000), gate.epoch) }
        assertEquals(0, stops)
    }

    @Test fun muteStopsListeningOverAReplyAtOnce() {
        val room = Room(echo = 0.0, headset = true)
        room.play(4, user = 3000)
        room.gate.pause()
        room.play(100, user = 3000)
        assertEquals(0, room.stops)
        assertFalse(room.gate.arm())
        assertFalse(Interruptions().allowed(muted = true, proven = true, private = true, canceller = true))
    }

    @Test fun wordsAtTheLastMomentOfAReplyAreNotLost() {
        // The voice counted just before the reply ended by itself.
        val counted = Room(echo = 0.0, headset = true)
        counted.play(20)
        val first = counted.play(5, user = 3000)
        counted.gate.replyOver()
        assertTrue(counted.gate.talkedOver)
        assertTrue(counted.gate.arm())
        val pipe = Pipe()
        counted.gate.attach(pipe)
        counted.play(1, user = 3000)
        assertTrue(pipe.got.containsAll(first))
        // The voice had only begun. Normal listening takes over with what was heard.
        val begun = Room(echo = 0.0, headset = true)
        begun.play(20)
        val start = begun.play(2, user = 3000)
        begun.gate.replyOver()
        assertFalse(begun.gate.talkedOver)
        assertFalse(begun.gate.arm())
        begun.play(2, user = 3000)
        assertEquals(1, begun.stops)
        val next = Pipe()
        begun.gate.attach(next)
        begun.play(1, user = 3000)
        assertTrue(next.got.containsAll(start))
    }

    @Test fun withoutAnEchoCancellerOnlyPrivateListeningIsAllowed() {
        val rules = Interruptions()
        assertFalse(rules.allowed(muted = false, proven = true, private = false, canceller = false))
        assertTrue(rules.allowed(muted = false, proven = true, private = true, canceller = false))
        assertTrue(rules.allowed(muted = false, proven = true, private = false, canceller = true))
        assertFalse("a service that may ignore our sound", rules.allowed(muted = false, proven = false, private = true, canceller = true))
    }

    private fun Interruptions.speaker() = allowed(muted = false, proven = true, private = false, canceller = true)

    @Test fun twoFalseInterruptionsTurnItOffOnTheSpeakerForTheSession() {
        val rules = Interruptions()
        rules.stopped("The battery is at 80 percent", speaker = true)
        assertFalse(rules.settle(null))
        assertTrue("one mistake is forgiven", rules.speaker())
        assertTrue(rules.settle(words("open the settings")))
        rules.stopped("The battery is at 80 percent", speaker = true)
        assertFalse("our own words are not a request", rules.settle(words("battery is at 80")))
        assertTrue(rules.settle(words("open the settings")))
        assertFalse(rules.speaker())
        assertTrue(rules.allowed(muted = false, proven = true, private = true, canceller = true))
    }

    @Test fun aHeadsetNeverLosesItForSilence() {
        val rules = Interruptions()
        repeat(5) { rules.stopped("any reply", speaker = false); assertFalse(rules.settle(null)) }
        rules.stopped("open the settings now", speaker = false)
        assertTrue("only the user can say it there", rules.settle(words("open the settings")))
        assertTrue(rules.speaker())
    }

    @Test fun aMisheardReplyCannotKeepAnsweringItself() {
        val rules = Interruptions()
        var turns = 0
        while (rules.speaker() && turns < 50) {
            rules.stopped("reply number $turns", speaker = true)
            assertTrue(rules.settle(words("something completely different")))
            turns++
        }
        assertEquals(Interruptions.LIMIT, turns)
        assertTrue(rules.settle(words("a normal request")))
        assertTrue(rules.speaker())
    }

    @Test fun aStopRequestAlwaysCountsEvenWhenTheReplySaidIt() {
        val rules = Interruptions()
        for (word in listOf("stop", "وقف")) {
            assertTrue(word, words(word).stop)
            rules.stopped("Say stop or وقف to end the task", speaker = true)
            assertTrue(word, rules.settle(words(word)))
        }
    }

    @Test fun nothingIsDoneWithDoubtfulWordsAndMuteForgetsThem() {
        val rules = Interruptions()
        rules.stopped("a reply", speaker = true)
        assertTrue(rules.doubtful)
        rules.forget()
        assertFalse(rules.doubtful)
        assertTrue(rules.speaker())
        rules.stopped("a reply", speaker = false)
        assertFalse(rules.doubtful)
    }

    @Test fun ownWordsAreRecognizedInBothLanguages() {
        val arabic = "تم فتح الإعدادات، وتقدر الآن تغيّر مدة إيقاف الشاشة"
        assertTrue(Interruptions.repeats("فتح الاعدادات وتقدر الان", arabic))
        assertTrue(Interruptions.repeats("one word heard badly in here", "This has one word heard in here"))
        assertFalse(Interruptions.repeats("افتح واتساب", arabic))
        assertFalse(Interruptions.repeats("no, open the other one", "I can open the page for you"))
        assertTrue(Interruptions.repeats("…", arabic))
    }

    private companion object {
        fun sound(loud: Int) = ByteArray(1280).also {
            for (i in it.indices step 2) { it[i] = loud.toByte(); it[i + 1] = (loud shr 8).toByte() }
        }
    }
}
