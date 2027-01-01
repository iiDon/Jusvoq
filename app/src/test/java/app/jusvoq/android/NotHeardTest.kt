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

/** Issue #75. Somebody spoke and nothing was understood. Synthetic sounds through the real [VoiceGate]. */
class NotHeardTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    // ---- the limits ----

    private val random = Random(75)
    private fun between(a: Int, b: Int) = random.nextInt(a, b + 1)

    /** Loudness of each 40 ms. A syllable takes 0.12 to 0.24 s, swells and falls, and words have short gaps. */
    private fun speech(words: Int, loud: Int) = buildList {
        repeat(words) {
            repeat(between(1, 3)) {
                val top = loud * random.nextDouble(0.5, 1.5)
                val long = between(3, 6)
                for (i in 0 until long) add((top * (0.35 + 0.65 * kotlin.math.sin(Math.PI * (i + 0.5) / long))).toInt())
            }
            repeat(between(0, 3)) { add(40) }
        }
    }
    /** One to three bursts of 0.2 to 0.4 s, each falling from its start. */
    private fun cough() = buildList { repeat(between(1, 3)) { val top = between(2000, 9000); val long = between(5, 10); for (i in 0 until long) add((top * Math.pow(0.8, i.toDouble())).toInt()); repeat(between(3, 9)) { add(40) } } }
    private fun knocks() = buildList { repeat(between(2, 6)) { add(between(3000, 9000)); add(between(300, 900)); repeat(between(3, 8)) { add(40) } } }
    private fun steady() = between(400, 2500).let { level -> List(between(50, 190)) { (level * random.nextDouble(0.85, 1.15)).toInt() } }

    private fun voice(levels: List<Int>): VoiceGate.Voice {
        var time = 0L
        val gate = VoiceGate({ time }, {}, {}, {}, {})
        fun hear(loud: Int) { time += 40; gate.hear(sound(loud), gate.epoch) }
        gate.open()
        gate.arm()
        repeat(30) { hear(between(20, 60)) }
        var attached = false
        for (level in levels) {
            hear(level)
            if (!attached && gate.arm()) {
                attached = true
                gate.attach(object : VoiceGate.Sink {
                    override fun offer(pcm: ByteArray) = true
                    override fun unread() = 0
                    override fun finish() {}
                    override fun close() {}
                })
            }
        }
        return gate.voice() ?: VoiceGate.Voice(0, 0.0)
    }

    @Test fun aMessageThatWasNotShownDoesNotCount() {
        var now = 0L
        val rule = NotHeard { now }
        val voice = VoiceGate.Voice(46, 0.75)
        assertFalse("a task runs", rule.ask(2, voice) { false })
        now += 5_000
        assertTrue(rule.ask(2, voice) { true })
        now += 5_000
        var shown = false
        assertFalse(rule.ask(2, voice) { shown = true; true })
        assertFalse("not even tried within the minute", shown)
    }

    @Test fun theLimitsTellASentenceFromACough() {
        val n = 400
        val sounds = linkedMapOf<String, List<VoiceGate.Voice>>(
            "one word" to List(n) { voice(speech(1, between(600, 5000))) }, "two words" to List(n) { voice(speech(2, between(600, 5000))) },
            "four words" to List(n) { voice(speech(4, between(600, 5000))) }, "seven words" to List(n) { voice(speech(7, between(600, 5000))) },
            "cough" to List(n) { voice(cough()) }, "knocks" to List(n) { voice(knocks()) }, "fan, engine" to List(n) { voice(steady()) })
        fun share(all: List<VoiceGate.Voice>, fits: (VoiceGate.Voice) -> Boolean) = 100.0 * all.count(fits) / all.size
        println("Not heard: asked about, in %, by loud pieces needed | " + listOf(10, 15, 20, 25, 30).joinToString(" | ") + " | 30 without the variation")
        for ((name, all) in sounds) println("Not heard: $name | " + listOf(10, 15, 20, 25, 30).joinToString(" | ") { least ->
            "%.0f".format(java.util.Locale.ROOT, share(all) { it.loud in least..NotHeard.TOO_LONG && it.variation >= NotHeard.VARIES }) } + " | %.0f".format(java.util.Locale.ROOT, share(all) { it.loud >= NotHeard.LONG }))
        fun asked(name: String) = share(sounds.getValue(name)) { NotHeard.spoke(0, it) }
        assertTrue("${asked("four words")}", asked("four words") >= 70)
        assertTrue("${asked("seven words")}", asked("seven words") >= 98)
        for (noise in listOf("cough", "knocks", "fan, engine")) assertTrue("$noise ${asked(noise)}", asked(noise) <= 5)
        // Partial words need less voice, and even they do not turn a knock into a sentence.
        assertTrue(share(sounds.getValue("two words")) { NotHeard.spoke(1, it) } >= 90)
    }

    @Test fun anHourOfNoiseIsNotAnsweredWithQuestions() {
        var time = 0L
        val ask = NotHeard { time }
        var asked = 0
        // Something like a voice every ten seconds, and nothing is ever understood.
        repeat(360) { time += 10_000; if (ask.ask(0, VoiceGate.Voice(60, 0.6))) asked++ }
        assertEquals(NotHeard.MOST, asked)
        ask.understood()
        assertTrue("after real words it may ask again", ask.ask(2, VoiceGate.Voice(30, 0.5)))
        assertFalse("but not twice in a row", ask.ask(2, VoiceGate.Voice(30, 0.5)))
    }

    @Test fun withoutOurMicrophoneOnlyWordsCount() {
        assertTrue(NotHeard.spoke(2, null))
        assertFalse(NotHeard.spoke(1, null))
        assertFalse(NotHeard.spoke(0, null))
    }

    // ---- what the user gets ----

    private class Rig(override val readOnly: Boolean = false, override val english: Boolean = true, override val quiet: Boolean = false, override val silent: Boolean = false) : ChatHands, ChatModel, ChatSettings {
        override val guide = false
        override val drawing = false
        val time = VirtualTime()
        val said = mutableListOf<String>()
        val memory = mutableListOf<Line>()
        val sent = mutableListOf<String>()
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { memory += it }, this, { said += it }, {}, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }
        val shown get() = Call.state.value.lines.map { it.text }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject = error("not used")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            sent += turns.joinToString("\n") { it.content.toString() }
            delay(1000)
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "done"))), "fake")
        }
    }

    @Test fun itIsShownAndReadAndNoPartOfTheConversation() {
        for (english in listOf(true, false)) {
            val rig = Rig(english = english)
            assertTrue(rig.chat.notice(NotHeard.SAID, false))
            rig.time.run()
            val text = if (english) "I didn't catch that. Say it again." else "ما سمعتك زين، قلها مرة ثانية."
            assertEquals(listOf(text), rig.said)
            assertEquals(listOf(text), rig.shown)
            assertEquals(0, rig.memory.size + rig.sent.size)
            rig.chat.ask("tell me a story")
            rig.time.run()
            assertFalse(text in rig.sent.single())
        }
    }

    @Test fun privateAndQuietSessionsOnlyShowItAndASilentOneDoesNothing() {
        for (make in listOf({ Rig(readOnly = true) }, { Rig(quiet = true) })) {
            val rig = make()
            assertTrue(rig.chat.notice(NotHeard.SAID, false))
            rig.time.run()
            assertEquals(0, rig.said.size)
            assertEquals(1, rig.shown.size)
        }
        val silent = Rig(silent = true)
        assertFalse(silent.chat.notice(NotHeard.SAID, false))
        assertEquals(0, silent.shown.size)
    }

    @Test fun overARunningTaskOnlyTheMissingInternetIsShown() {
        val rig = Rig()
        rig.chat.ask("tell me a story")
        rig.time.run(500)
        assertTrue(rig.chat.busy)
        val before = rig.shown.size
        assertFalse(rig.chat.notice(NotHeard.SAID, false))
        assertEquals(before, rig.shown.size)
        assertTrue(rig.chat.notice(NotHeard.OFFLINE, true))
        assertEquals(before + 1, rig.shown.size)
        assertEquals("not read over the task", 0, rig.said.size)
    }

    private companion object {
        fun sound(loud: Int) = ByteArray(1280).also { for (i in it.indices step 2) { it[i] = loud.toByte(); it[i + 1] = (loud shr 8).toByte() } }
    }
}
