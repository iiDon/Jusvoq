package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

/**
 * Issue #75. From the last sound of the user to the first sound of the reply, with the real [VoiceGate], [EarlyCue], [Chat] and [ReplyEar]
 * on one clock. The recognizer's times are the medians measured on the emulator. "Before" runs the same code without what is new.
 */
class QuickStartTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    /** Where the reply is heard. [KNOWN]: a speaker whose echo an earlier reply taught. [CLOSED]: no voice can stop a reply. */
    private enum class Place { HEADSET, KNOWN, NEW, CLOSED }

    /** One sentence. Times are ms after its last sound. [end] is null when our own wait ends the sound. */
    private class Sentence(val pieces: Int, val partials: List<Pair<Long, String>>, val end: Long?, val final: Long) { val words = partials.last().second }

    private class Rig(val new: Boolean, val model: Long, val place: Place = Place.HEADSET, val voiceDelay: Long = 90, echo: Double = 0.02,
        override val readOnly: Boolean = false, seed: Int = 1) : ChatHands, ChatModel {
        val time = VirtualTime()
        val requests = mutableListOf<Pair<Long, String>>()
        val heard = mutableListOf<Long>()
        /** Everything any recognizer got. */
        val got = mutableListOf<ByteArray>()
        var stops = 0
        private var reading = false
        private var deafUntil = 0L
        private val random = Random(seed)
        private val reply = buildList {
            while (size < 500) {
                val word = random.nextInt(1500, 9000)
                repeat(random.nextInt(4, 12)) { add((word * random.nextDouble(0.5, 1.0)).toInt()) }
                repeat(random.nextInt(0, 6)) { add(20) }
            }
        }
        private val share = if (place == Place.HEADSET || place == Place.CLOSED) 0.0 else echo
        private val echo = ReplyEar.Echo(echo * 1.2, 9000.0).takeIf { place == Place.KNOWN }
        private var playedFrom = -1L
        val script = ArrayDeque<Sentence>()
        private var now: Sentence? = null
        private var cycle = Any()
        val gate: VoiceGate = VoiceGate({ time.now }, { time.later(0, ::listen) }, {}, { ended() }, {})
        val chat: Chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, ::speak, {}, PendingEnd(), { time.now }, gate) {}
        val cue = EarlyCue(time::later, chat::prepare, chat::dropEarly) { if (new) gate.heardOut() else null }

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
            gate.open()
            gate.arm()
        }

        private fun listen() {
            if (gate.attached || playedFrom >= 0 && reading && !gate.talkedOver) return
            if (reading) { reading = false; stops++ }
            cycle = Any()
            now = script.removeFirstOrNull()
            gate.attach(object : VoiceGate.Sink {
                override fun offer(pcm: ByteArray) = got.add(pcm)
                override fun unread() = 0
                override fun finish() {}
                override fun close() {}
            })
        }

        private fun ended() {
            val s = now?.takeIf { it.end == null } ?: return
            time.later(s.final - SentenceEnd.SETTLED * 40) { final(s.words) }
        }

        /** The same order as SystemSpeech. */
        fun final(words: String) {
            now = null
            if (new && overReply()) gate.judged(chat.replyAfter(words))
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(words)).also { it.sound = gate.sound(); it.firstDispatch { _, _ -> } })
            gate.end(words = true)
            cue.discard()
            time.later(350) { if (!reading && gate.arm()) listen() }
        }

        /** What SystemSpeech.hearsOverReply decides. */
        private fun overReply() = place == Place.HEADSET || echo != null && gate.louderThan(echo.level)

        private fun speak(text: String) {
            val until = gate.goOnUntil() ?: 0
            cue.discard()
            gate.pause()
            reading = true
            val sound = ReplySound { time.now }
            sound.format(16_000, 1)
            reply.forEach { sound.add(sound(it)) }
            time.later(voiceDelay) { heard += time.now; playedFrom = time.now; sound.reached(0) }
            if (place == Place.CLOSED) return
            deafUntil = if (place == Place.HEADSET) 0 else time.now + 160 // another microphone session with an echo canceller
            gate.open()
            gate.guard(ReplyEar(sound.takeUnless { place == Place.HEADSET }, if (new) echo else null, until))
        }

        fun sound(loud: Int, pieces: Int): List<ByteArray> = List(pieces) {
            time.run(time.now + 40)
            val own = if (playedFrom < 0 || !reading) 0.0 else reply.getOrElse(((time.now - playedFrom) / 40).toInt() - 2) { 0 } * share * random.nextDouble(0.8, 1.2)
            sound(maxOf(loud, own.toInt(), 20)).also { if (time.now >= deafUntil) gate.hear(it, gate.epoch) }
        }

        /** Says [s] and gives the time of its last sound. */
        fun say(s: Sentence): Long {
            script += s
            val last = time.now + s.pieces * 40
            for ((at, words) in s.partials) time.later(last + at - time.now) {
                gate.words(chat.silenceAfter(words))
                cue.partial(cycle, words)
            }
            s.end?.let { time.later(last + it - time.now) { gate.finish(); cue.speechEnded() } }
            if (s.end != null) time.later(last + s.final - time.now) { final(s.words) }
            sound(VOICE, s.pieces)
            return last
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen(): String { delay(50); return "the screen" }
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override fun answer(question: PhoneQuestion, english: Boolean) = "It's 5 PM."
        override suspend fun run(call: ToolCall): JSONObject = error("not used")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += time.now to turns.last().content.getJSONArray("parts").getJSONObject(0).getString("text")
            delay(model)
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "Here is the answer."))), "fake")
        }
    }

    private class Case(val name: String, val voice: Long, val sentences: List<Sentence>)

    private val cases = listOf(
        Case("English short", 90, listOf(Sentence(28, listOf(-440L to "Why is", 270L to "Why is the sky blue"), 640, 650))),
        Case("English pause", 90, listOf(
            Sentence(25, listOf(30L to "What is the best way"), 640, 650),
            Sentence(40, listOf(80L to "To save battery on this phone"), 600, 610))),
        Case("English open", 90, listOf(Sentence(42, listOf(-280L to "Write a short poem about", 320L to "Write a short poem about the sea"), 640, 650))),
        Case("Arabic short", 150, listOf(Sentence(44, listOf(-300L to "ليش", 395L to "ليش السماء زرقاء"), null, 870))),
        Case("Arabic pause", 130, listOf(
            Sentence(39, listOf(-130L to "وشو افضل", 290L to "وشو افضل طريقه"), 640, 760),
            Sentence(56, listOf(160L to "لتوفير بطاريه الجوال"), null, 790))),
        Case("Arabic open", 120, listOf(Sentence(75, listOf(-1250L to "اكتب لي قصيده", -300L to "اكتب لي قصيده قصيره عن", 455L to "اكتب لي قصيده قصيره عن البحر"), 820, 970))),
    )

    /** Ms from the last sound to the voice, and the number of requests. */
    private fun run(case: Case, new: Boolean, model: Long, place: Place = Place.HEADSET, readOnly: Boolean = false): Pair<Long, Int> {
        val rig = Rig(new, model, place, case.voice, readOnly = readOnly)
        rig.sound(20, 20)
        var last = 0L
        case.sentences.forEachIndexed { i, s -> if (i > 0) rig.sound(20, 15); last = rig.say(s) }
        rig.sound(20, 100)
        assertEquals("${case.name}: one reply, after the last words", 1, rig.heard.size)
        assertTrue("${case.name}: at most two early requests and the real one for each part", rig.requests.size <= 3 * case.sentences.size)
        return rig.heard.single() - last to rig.requests.size
    }

    @Test fun theVoiceStartsSoonerInTheMeasuredCases() {
        println("| Case | " + MODELS.joinToString(" | ") { "${it / 1000.0} s" } + " | requests |")
        for (place in listOf(Place.HEADSET, Place.NEW)) for (case in cases) {
            val rows = MODELS.map { run(case, false, it, place) to run(case, true, it, place) }
            println("| $place ${case.name} | " + rows.joinToString(" | ") { (a, b) -> "%.2f → %.2f".format(a.first / 1000.0, b.first / 1000.0) } +
                " | ${rows.map { it.first.second }} → ${rows.map { it.second.second }} |")
            for ((before, after) in rows) {
                assertTrue("${case.name}: ${before.first} → ${after.first}", after.first <= before.first + 40) // one look at the microphone
                assertTrue("${case.name}: no more requests", after.second <= before.second)
                assertTrue("never sooner than 0.76 s", after.first >= SentenceEnd.SETTLED * 40)
            }
        }
        for (name in listOf("English short", "Arabic short")) {
            val case = cases.first { it.name == name }
            assertTrue(name, run(case, false, 300).first - run(case, true, 300).first >= 400)
        }
    }

    @Test fun openWordsAndPrivateSessionsKeepTheLongWait() {
        for (case in cases.filter { it.name.endsWith("open") }) assertTrue(run(case, true, 10).first >= 1520)
        for (case in cases.filter { it.name.endsWith("short") }) for (model in MODELS)
            assertEquals(case.name, run(case, false, model, readOnly = true), run(case, true, model, readOnly = true))
    }

    @Test fun whatThePhoneAnswersItselfIsReadAfterThreeQuartersOfASecond() {
        for ((new, from) in listOf(false to 1520L, true to 760L)) for (words in listOf("what time is it", "كم الساعة")) {
            val rig = Rig(new, 300)
            rig.sound(20, 20)
            val last = rig.say(Sentence(28, listOf(100L to words), 500, 510))
            rig.sound(20, 60)
            assertTrue("$words: ${rig.heard}", rig.heard.single() - last - rig.voiceDelay in from..from + 60)
        }
    }

    @Test fun aQuietVoiceOrALoudEchoKeepsTheLongWait() {
        for (echo in listOf(0.02 to true, 0.3 to false)) {
            val rig = Rig(true, 300, Place.KNOWN, echo = echo.first)
            rig.sound(20, 20)
            val last = rig.say(cases.first().sentences.single())
            rig.sound(20, 60)
            assertEquals("echo ${echo.first}", echo.second, rig.heard.single() - last < 1520)
        }
    }

    /** What became of words that start [pause] pieces after a question that sounds complete. */
    private enum class Fate { JOINED, STOPPED_THE_VOICE, LOST }

    private fun fate(new: Boolean, model: Long, place: Place, pause: Int, seed: Int, words: Int = 25): Pair<Fate, Int> {
        val rig = Rig(new, model, place, seed = seed)
        rig.sound(20, 20)
        rig.say(Sentence(28, listOf(270L to "Why is the sky blue"), 640, 650))
        rig.sound(20, pause)
        val rest = rig.sound(VOICE, words)
        rig.sound(20, 40)
        val missing = rest.count { r -> rig.got.none { it === r } }
        return when {
            missing == words -> Fate.LOST
            rig.stops > 0 -> Fate.STOPPED_THE_VOICE
            else -> Fate.JOINED
        } to missing
    }

    @Test fun wordsAfterAShortPauseAreNotLostMoreOften() {
        for (place in Place.entries) for (model in MODELS) {
            val counts = listOf(false, true).map { new ->
                val all = (17..40).flatMap { pause -> (1..5).map { seed -> Triple(pause, seed, fate(new, model, place, pause, seed)) } }
                println("$place model $model ${if (new) "after " else "before"} " + Fate.entries.joinToString { f -> "$f ${all.count { it.third.first == f }}" } +
                    ", pieces missing at most ${all.filter { it.third.first != Fate.LOST }.maxOf { it.third.second }}, lost from ${all.filter { it.third.first == Fate.LOST }.minOfOrNull { it.first * 40 }}")
                all.filter { it.third.first == Fate.LOST }.map { it.first to it.second }.toSet()
            }
            assertTrue("$place, $model: ${counts[1] - counts[0]}", counts[0].containsAll(counts[1]))
        }
    }

    /** On a speaker the microphone opens again for the reply. A word of a quarter second can fall into that moment, but fewer are lost in all. */
    @Test fun aShortAfterthoughtIsNotLostMoreOftenEither() {
        for (place in Place.entries) for (model in MODELS) for (words in listOf(6, 8, 12)) {
            val (before, after) = listOf(false, true).map { new ->
                (17..50).flatMap { pause -> (1..3).map { seed -> Triple(pause, seed, fate(new, model, place, pause, seed, words).first) } }.filter { it.third == Fate.LOST }
            }
            println("$place $words pieces, model $model: lost of 102 ${before.size} → ${after.size}, to 1.6 s ${before.count { it.first <= 40 }} → ${after.count { it.first <= 40 }}, new " +
                (after.map { it.first }.toSet() - before.map { it.first }.toSet()).map { it * 40 })
            assertTrue("$place, $model, $words pieces", after.count { it.first <= 40 } <= before.count { it.first <= 40 })
            if (place == Place.KNOWN) assertTrue("$model, $words pieces: ${before.size} → ${after.size}", after.size <= before.size)
        }
    }

    @Test fun theReplyDoesNotStopItselfWhileItListensFromTheStart() {
        // The echo can be up to three times what the reply before had.
        for (echo in listOf(0.02, 0.1, 0.3, 1.0)) for (change in listOf(0.5, 1.0, 2.0, 3.0)) for (seed in 1..20) {
            var time = 1_000L
            var stops = 0
            val random = Random(seed)
            val gate = VoiceGate({ time }, { stops++ }, {}, {}, {})
            val known = ReplySound { time }
            known.format(16_000, 1)
            val reply = List(100) { random.nextInt(20, 9000) }.onEach { known.add(sound(it)) }
            gate.open()
            gate.guard(ReplyEar(known, ReplyEar.Echo(echo, 9000.0), time + 760))
            known.reached(0)
            for (i in reply.indices) {
                time += 40
                gate.hear(sound(maxOf(20, ((reply.getOrElse(i - 2) { 0 }) * echo * change).toInt())), gate.epoch)
            }
            assertEquals("echo $echo × $change, seed $seed", 0, stops)
        }
    }

    @Test fun aReplyTeachesItsEchoOnlyWhenItWasLongEnough() {
        var time = 0L
        val known = ReplySound { time }
        known.format(16_000, 1)
        repeat(100) { known.add(sound(5000)) }
        known.reached(0)
        val ear = ReplyEar(known)
        repeat(ReplyEar.LEARN - 1) { time += 40; assertFalse(ear.hear(500.0, 20.0, time)) }
        assertNull(ear.learnedEcho)
        time += 40
        ear.hear(500.0, 20.0, time)
        assertEquals(0.1, checkNotNull(ear.learnedEcho).share, 0.01)
        assertNull("nothing to learn in a headset", ReplyEar(null).learnedEcho)
    }

    // ---- the early request ----

    @Test fun oneRequestIsKeptForTheTimeAfterTheVoice() {
        val rig = Rig(new = true, model = 600)
        rig.sound(20, 20)
        val last = rig.say(cases.last().sentences.single())
        rig.sound(20, 22)
        assertEquals(listOf("اكتب لي قصيده", "اكتب لي قصيده قصيره عن البحر"), rig.requests.map { it.second })
        assertTrue("before the final words", rig.requests.last().first < last + 700)
        assertEquals("nothing is shown yet", 0, Call.state.value.lines.size)
    }

    @Test fun unchangedWordsAreAskedOnce() {
        val rig = Rig(new = true, model = 600)
        rig.sound(20, 20)
        rig.say(Sentence(42, listOf(-600L to "Why is the sky blue"), 640, 650))
        rig.sound(20, 60)
        assertEquals(1, rig.requests.size)
    }

    @Test fun withoutOurMicrophoneTheOldTimeStays() {
        val time = VirtualTime()
        val asked = mutableListOf<Triple<Long, String, Boolean>>()
        val cue = EarlyCue(time::later, { _, words, talking -> asked += Triple(time.now, words, talking) }, {})
        val cycle = Any()
        cue.partial(cycle, "why is")
        time.run(1_000)
        cue.partial(cycle, "why is the sky blue")
        time.run(3_000)
        cue.speechEnded()
        assertEquals(listOf(Triple(350L, "why is", false), Triple(1_350L, "why is the sky blue", false)), asked)
    }

    @Test fun aSilentUserNeedsLessTimeAndATalkingOneIsOfferedAgain() {
        val time = VirtualTime()
        val asked = mutableListOf<Pair<Long, Boolean>>()
        val cue = EarlyCue(time::later, { _, _, talking -> asked += time.now to talking }, {}) { time.now >= 600 }
        val cycle = Any()
        cue.partial(cycle, "why is the sky")
        time.run(700)
        assertEquals(listOf(350L to true, 630L to false), asked)
        cue.partial(cycle, "why is the sky blue")
        time.run(2_000)
        assertEquals(820L to false, asked.last())
        assertEquals(3, asked.size)
    }

    private companion object {
        const val VOICE = 3000
        val MODELS = listOf(300L, 600L, 1200L)
        fun sound(loud: Int) = ByteArray(1280).also {
            for (i in it.indices step 2) { it[i] = loud.toByte(); it[i + 1] = (loud shr 8).toByte() }
        }
    }
}
