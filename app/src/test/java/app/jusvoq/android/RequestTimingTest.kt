package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Modifier

/** Issue #75. Where the time of a request went, in numbers and nothing else. */
class RequestTimingTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(override val readOnly: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val times = RequestTimes()
        val last get() = times.list.value.first()
        override val onPlan = true
        override val appNames = AppNames(listOf("WhatsApp" to "com.whatsapp"))
        val chat: Chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { time.later(200) { heard() } }, {}, PendingEnd(), { time.now }, times = times) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
            time.run(5000)
        }

        private fun heard() = chat.replyHeard()

        fun final(words: String) {
            val now = time.now
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(words)).also {
                it.sound = VoiceGate.Sound(now - 800, now - 320)
                it.firstDispatch { _, _ -> }
            })
            time.run()
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = SECRET
        override suspend fun picture(): String? { delay(100); return null }
        override fun window(): Any? = "window"
        override fun answer(question: PhoneQuestion, english: Boolean) = SECRET
        override suspend fun run(call: ToolCall): JSONObject { delay(400); return JSONObject().put("ok", true) }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject {
            beforeDispatch(); delay(250)
            return JSONObject().put("ok", true)
        }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            val clock = checkNotNull(currentCoroutineContext()[ModelClock])
            delay(1500)
            clock.event("response.created")
            clock.event("response.output_text.delta")
            delay(600)
            clock.used(TokenUsage(9000, 8000, 40))
            val asked = turns.last().content.getJSONArray("parts").getJSONObject(0).has("text")
            val part = if (asked && !readOnly) JSONObject().put("functionCall", JSONObject().put("id", "c").put("name", "act")
                .put("args", JSONObject().put("lines", JSONArray().put("tap 1")))) else JSONObject().put("text", SECRET)
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    @Test fun aNormalRequestIsTimedFromTheLastSound() {
        val rig = Rig()
        rig.final("find $SECRET now")
        assertEquals(RequestNumbers(AnswerRoute.NORMAL, plan = true, lastSound = 0, soundEnd = 480, finalWords = 800, sent = 900,
            firstOutput = 2400, answered = 3000, actionStart = 3000, actionDone = 3400, replyStart = 5600, replyHeard = 5800,
            modelSteps = 2, input = 18000, cached = 16000, output = 80), rig.last)
        assertEquals(3400L, rig.last.total)
        assertEquals("Hearing you 0.8 s · Preparing 0.1 s · ChatGPT 2.1 s · Action 0.4 s · Starting the voice 0.2 s",
            RequestTimesText.summary(rig.last, english = true))
        assertEquals("سماع كلامك 0.8 ث · التجهيز 0.1 ث · ChatGPT 2.1 ث · التنفيذ 0.4 ث · بدء الصوت 0.2 ث",
            RequestTimesText.summary(rig.last, english = false).replace("\u200F", ""))
    }

    @Test fun anEarlyRequestCountsOnlyWhatWasStillAwaited() {
        val rig = Rig()
        rig.chat.prepare(Any(), "find $SECRET now")
        rig.time.run(rig.time.now + 1000)
        rig.final("find $SECRET now")
        assertEquals(AnswerRoute.EARLY, rig.last.route)
        assertTrue(rig.last.sent!! < rig.last.finalWords)
        assertTrue(RequestTimesText.summary(rig.last, english = true).startsWith("Hearing you 0.8 s · ChatGPT 1.2 s · Action 0.4 s"))
    }

    @Test fun thePhonesOwnAnswersAndActionsUseNoModel() {
        val rig = Rig()
        rig.final("open WhatsApp")
        assertEquals(AnswerRoute.PHONE, rig.last.route)
        assertEquals("Hearing you 0.8 s · Action 0.3 s", RequestTimesText.summary(rig.last, english = true))
        rig.final("what time is it")
        assertEquals(AnswerRoute.PHONE, rig.last.route)
        assertEquals(1000L, rig.last.total)
        assertEquals(0, rig.last.modelSteps)
        assertNull(rig.last.input)
    }

    @Test fun onlyTheLastTwentyVoiceRequestsAreKept() {
        val rig = Rig()
        rig.chat.ask("open WhatsApp") // typed
        rig.time.run()
        assertEquals(0, rig.times.list.value.size)
        repeat(25) { rig.final("open WhatsApp") }
        assertEquals(RequestTimes.KEPT, rig.times.list.value.size)
    }

    @Test fun aTimingHoldsNumbersOnly() {
        val allowed = setOf("long", "int", "boolean", "java.lang.Long", "java.lang.Integer", AnswerRoute::class.java.name)
        val fields = RequestNumbers::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
        assertTrue(fields.isNotEmpty())
        for (f in fields) assertTrue("${f.name}: ${f.type.name}", f.type.name in allowed)
        for (private in listOf(false, true)) {
            val rig = Rig(readOnly = private)
            for (words in listOf("find $SECRET now", "ابحث عن $SECRET الآن", "open WhatsApp", "what time is it")) rig.final(words)
            assertEquals(4, rig.times.list.value.size)
            for (english in listOf(true, false)) {
                val text = RequestTimesText.all(rig.times.list.value, english) + rig.times.list.value
                for (word in listOf(SECRET, "WhatsApp", "whatsapp", "find", "ابحث", "tap", "window")) assertFalse(word, word in text)
            }
        }
    }

    @Test fun aRepeatedHttpRequestCountsFromTheOneThatWasAnswered() {
        var now = 0L
        val clock = ModelClock { now }
        clock.sent()
        now = 700; clock.sent()
        now = 1000; clock.event("response.output_item.added")
        assertNull(clock.first)
        now = 1200; clock.event("response.function_call_arguments.delta")
        now = 1300; clock.event("response.output_text.delta"); clock.sent()
        assertEquals(700L, clock.sent)
        assertEquals(1200L, clock.first)
    }

    private companion object { const val SECRET = "SENTINEL_PRIVATE_WORDS" }
}
