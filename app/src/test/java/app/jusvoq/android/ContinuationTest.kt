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

/** Issue #75. Sound, partial words, the real [VoiceGate] and the real [Chat] on one clock: what an early end may cost. */
class ContinuationTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(override val readOnly: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val said = mutableListOf<Pair<Long, String>>()
        val times = RequestTimes()
        var delay = 300L
        var tool = true
        override val appNames = AppNames(listOf("WhatsApp" to "com.whatsapp"))
        val gate = VoiceGate({ time.now }, {}, {}, {}, {})
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += time.now to it }, {}, PendingEnd(), { time.now }, gate, times) {}
        val cue = EarlyCue(time::later, chat::prepare, chat::dropEarly)
        var ended = false
        var cycle = Any()

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
            gate.open()
            listen()
        }

        fun listen() {
            ended = false
            cycle = Any()
            gate.attach(object : VoiceGate.Sink {
                override fun offer(pcm: ByteArray) = true
                override fun unread() = 0
                override fun finish() { ended = true }
                override fun close() { ended = true }
            })
        }

        fun sound(loud: Int, pieces: Int) = repeat(pieces) {
            time.run(time.now + 40)
            gate.hear(ByteArray(1280) { i -> (if (i % 2 == 0) loud else loud shr 8).toByte() }, gate.epoch)
        }

        /** Says [words], whose partial result is there at once, and is quiet until the sound ends. Gives the silence in ms. */
        fun say(words: String): Long {
            sound(3000, 20)
            gate.words(chat.silenceAfter(words))
            cue.partial(cycle, words)
            val from = time.now
            while (!ended) sound(20, 1)
            return time.now - from
        }

        /** The same order as SystemSpeech. */
        fun final(words: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(words)).also { it.sound = gate.sound(); it.firstDispatch { _, _ -> } })
            gate.end(words = true)
            cue.discard()
        }

        /** The user goes on with [words] while the first ones are being recognized and answered. */
        fun goOn(first: String, words: String) {
            sound(20, 4)
            sound(3000, 6)
            final(first)
            sound(3000, 30)
            assertEquals("nothing acts or speaks over the user", 0, ran.size + said.size)
            listen()
            say(words)
            final(words)
            sound(20, 250)
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override fun answer(question: PhoneQuestion, english: Boolean) = "It's 5 PM."
        override suspend fun run(call: ToolCall): JSONObject {
            ran += call.args.getJSONArray("lines").getString(0)
            return JSONObject().put("ok", true)
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            actionBatch(listOf(attempt.line), screen = null) { beforeDispatch(); ran += attempt.line; "done" }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            val last = turns.last().content.getJSONArray("parts").getJSONObject(0)
            delay(delay)
            val part = if (tool && last.has("text")) JSONObject().put("functionCall", JSONObject().put("id", "c${requests.size}").put("name", "act")
                .put("args", JSONObject().put("lines", JSONArray().put("tap ${requests.size}"))))
            else JSONObject().put("text", "done")
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    @Test fun stopDoesNotWaitForMoreWordsWhileATaskRuns() {
        for (word in listOf("stop", "وقف", "توقف")) {
            val rig = Rig().apply { delay = 5_000 }
            assertEquals("$word can go on with the music", SentenceEnd.SETTLED, rig.chat.silenceAfter(word))
            rig.chat.ask("find the cheapest one")
            rig.time.run(rig.time.now + 100)
            assertTrue(rig.chat.busy)
            assertEquals(word, SentenceEnd.COMPLETE, rig.chat.silenceAfter(word))
            assertEquals("other words wait as always", SentenceEnd.SETTLED, rig.chat.silenceAfter("no the other one"))
            rig.chat.ask(word)
            rig.time.run(rig.time.now + 100)
            assertFalse(rig.chat.busy)
        }
    }

    @Test fun nothingActsBetweenTheEarlyEndAndTheFinalWords() {
        for (words in listOf("open WhatsApp", "افتح واتساب", "find the brightness slider", "وين ألقى شريط السطوع", "what time is it", "كم الساعة")) {
            val rig = Rig()
            assertTrue(words, rig.say(words) < 800)
            rig.sound(20, 100)
            assertEquals(words, 0, rig.ran.size + rig.said.size)
            assertFalse(rig.chat.busy)
            rig.final(words)
            rig.sound(20, 100)
            assertEquals(words, 1, rig.ran.size + (if (rig.ran.isEmpty()) rig.said.size else 0))
        }
    }

    @Test fun aLocalRequestWaitsForTheRestAndTheModelGetsBoth() {
        for ((first, rest) in listOf("open WhatsApp" to "and send Mohammed I am late", "افتح واتساب" to "وارسل لمحمد اني بتأخر")) {
            val rig = Rig()
            rig.tool = false
            assertEquals(480, rig.say(first))
            rig.goOn(first, rest)
            assertEquals("the phone did not act on half a sentence", emptyList<String>(), rig.ran)
            val asked = rig.requests.single()
            assertTrue(asked, asked.indexOf(first) in 0 until asked.indexOf(rest))
        }
    }

    @Test fun aModelRequestTreatsTheRestAsACorrection() {
        for ((first, rest) in listOf("delete the old photos" to "no just the first one", "احذف الصور القديمة" to "لا الصورة الأولى فقط")) {
            val rig = Rig()
            assertEquals(760, rig.say(first))
            rig.goOn(first, rest)
            assertTrue(rig.requests.last { rest in it }.contains(first))
            assertEquals("only the step chosen after the correction runs", 1, rig.ran.size)
            assertNotEquals("tap 1", rig.ran.single())
        }
    }

    @Test fun aPrivateSessionKeepsTheFirstHalfToo() {
        val rig = Rig(readOnly = true)
        rig.tool = false
        rig.say("explain the first button")
        rig.goOn("explain the first button", "and the second button")
        assertTrue(rig.requests.last().contains("explain the first button"))
        assertTrue(rig.requests.last().contains("and the second button"))
    }

    @Test fun aSpokenAnswerWaitsUntilTheUserIsReallyDone() {
        for ((first, rest) in listOf("what time is it" to "in London", "كم الساعة" to "في لندن")) {
            val rig = Rig()
            rig.tool = false
            rig.say(first)
            rig.goOn(first, rest)
            assertEquals("only the whole question is answered aloud", listOf("done"), rig.said.map { it.second })
            assertTrue(rig.requests.last().contains(first))
            assertTrue("the first answer is still on the screen", Call.state.value.lines.any { it.text == "It's 5 PM." })
        }
    }

    @Test fun withoutMoreWordsTheAnswerIsReadAfterTheOldLimit() {
        val rig = Rig()
        val silence = rig.say("what time is it")
        rig.final("what time is it")
        val from = rig.time.now - silence
        rig.sound(20, 100)
        val (at, text) = rig.said.single()
        assertEquals("It's 5 PM.", text)
        assertTrue("${at - from}", at - from in 1500..1600)
    }

    @Test fun stoppingCancelsAReplyThatStillWaits() {
        val rig = Rig()
        rig.say("what time is it")
        rig.final("what time is it")
        rig.sound(20, 2)
        rig.chat.stop()
        rig.sound(20, 100)
        assertEquals(0, rig.said.size)
    }

    @Test fun aNoiseThatNeverEndsHoldsAnActionOnlyForAWhile() {
        val rig = Rig()
        rig.say("open WhatsApp")
        rig.sound(3000, 10)
        rig.final("open WhatsApp")
        rig.sound(3000, 150)
        assertEquals(0, rig.ran.size)
        rig.sound(3000, 60)
        assertEquals(listOf("open \"com.whatsapp\""), rig.ran)
    }

    @Test fun aNoiseWithoutWordsLetsTheRequestGoOn() {
        val rig = Rig()
        rig.say("open WhatsApp")
        rig.sound(3000, 10)
        rig.final("open WhatsApp")
        rig.listen()
        rig.sound(20, 10)
        assertEquals(0, rig.ran.size)
        rig.gate.end(words = false)
        rig.sound(20, 3)
        assertEquals(1, rig.ran.size)
    }
}
