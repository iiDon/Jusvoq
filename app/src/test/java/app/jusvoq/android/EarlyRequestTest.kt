package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. A request made from partial words may only look and ask. The phone waits for the final transcript. */
class EarlyRequestTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(override val readOnly: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<String>()
        val requests = mutableListOf<String>()
        var cancelled = 0
        var looks = 0
        var shots = 0
        var page: Any = "window"
        var text = "the screen"
        var failNext = false
        var said = mutableListOf<String>()
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, {}, PendingEnd(), { time.now }) {}
        val cue = EarlyCue(time::later, chat::prepare, chat::dropEarly)
        var cycle = Any()

        init {
            Call.access = SessionAccess()
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun pass(ms: Long) = time.run(time.now + ms)
        fun partial(words: String) = cue.partial(cycle, words)
        /** The same order as SystemSpeech: the final words first, then the end of the cycle. */
        fun final(words: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(words)).also { it.firstDispatch { _, _ -> } })
            cue.discard()
            cycle = Any()
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen(): String { looks++; return text }
        override suspend fun picture(): String? { shots++; return "jpeg" }
        override fun window(): Any? = page
        override suspend fun run(call: ToolCall): JSONObject {
            ran += call.args.getJSONArray("lines").getString(0)
            return JSONObject().put("ok", true).put("screen", "after")
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject {
            beforeDispatch(); ran += attempt.line
            return JSONObject().put("ok", true)
        }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            val words = turns.last().content.getJSONArray("parts").getJSONObject(0)
            requests += words.optString("text", "result")
            val fail = failNext.also { failNext = false }
            try { delay(1000) } catch (e: CancellationException) { cancelled++; throw e }
            if (fail) throw ActionFailed("Provider HTTP 429")
            val part = if (words.has("text")) JSONObject().put("functionCall", JSONObject().put("id", "c${requests.size}").put("name", "act")
                .put("args", JSONObject().put("lines", JSONArray().put("open \"${words.getString("text")}\""))))
            else JSONObject().put("text", "done")
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    private val phrases = listOf("open the pizza app", "افتح تطبيق البيتزا")

    @Test fun nothingRunsBeforeTheFinalWordsEvenWhenTheAnswerIsReady() {
        for (words in phrases) {
            val rig = Rig()
            rig.partial(words)
            rig.pass(30_000)
            assertEquals(listOf(words), rig.requests)
            assertEquals(emptyList<String>(), rig.ran)
            assertFalse(rig.chat.busy)
            assertEquals(0, Call.state.value.lines.size)
        }
    }

    @Test fun matchingFinalWordsUseTheAnswerWithoutASecondRequest() {
        for (words in phrases) for (last in listOf(words, "$words.", " $words ")) {
            val rig = Rig()
            rig.partial(words)
            rig.pass(800)
            rig.final(last)
            rig.pass(10_000)
            assertEquals(listOf(words, "result"), rig.requests)
            assertEquals(1, rig.ran.size)
            assertEquals(0, rig.cancelled)
        }
    }

    @Test fun differentFinalWordsNeverRunTheEarlyAnswer() {
        for ((early, last) in listOf("open the pizza app" to "open the pasta app", "open the pizza app" to "open the pizza app tomorrow",
            "افتح تطبيق البيتزا" to "لا تفتح تطبيق البيتزا", "delete the first photo" to "delete the first photo?")) for (waited in listOf(500L, 2000L)) {
            val rig = Rig()
            rig.partial(early)
            rig.pass(waited)
            rig.final(last)
            rig.pass(10_000)
            assertEquals(listOf(early, last, "result"), rig.requests)
            assertEquals(listOf("open \"$last\""), rig.ran)
            assertEquals("the unchanged picture is reused", 2, rig.shots)
        }
    }

    @Test fun aChangedWindowOrScreenDiscardsTheAnswerAndThePicture() {
        for (change in listOf<(Rig) -> Unit>({ it.page = "other" }, { it.text = "new rows" }, { it.pass(11_000) })) {
            val rig = Rig()
            rig.partial(phrases[0])
            rig.pass(600)
            change(rig)
            rig.final(phrases[0])
            rig.pass(10_000)
            assertEquals(listOf(phrases[0], phrases[0], "result"), rig.requests)
            assertEquals(1, rig.ran.size)
            assertEquals(3, rig.shots)
        }
    }

    @Test fun oneUtteranceCostsAtMostTwoEarlyRequests() {
        val rig = Rig()
        for (words in listOf("open the", "open the pizza", "open the pizza app", "open the pizza app now")) {
            rig.partial(words)
            rig.pass(400)
        }
        assertEquals(listOf("open the", "open the pizza"), rig.requests)
        assertEquals("replaced requests stop", 2, rig.cancelled)
        rig.final("open the pizza app now")
        rig.pass(10_000)
        assertEquals(listOf("open \"open the pizza app now\""), rig.ran)
        rig.partial("open the camera")
        rig.pass(400)
        assertEquals("a new utterance may ask again", "open the camera", rig.requests.last())
    }

    @Test fun wordsThatKeepChangingAskNothing() {
        val rig = Rig()
        for (words in listOf("open the", "open the pizza", "open the pizza app")) { rig.partial(words); rig.pass(300) }
        assertEquals(0, rig.requests.size)
        rig.cue.speechEnded()
        rig.pass(1)
        assertEquals(listOf("open the pizza app"), rig.requests)
    }

    @Test fun privateSessionsAndLocalCommandsNeverAskEarly() {
        val hidden = Rig(readOnly = true)
        hidden.partial(phrases[0])
        hidden.pass(5000)
        assertEquals(0, hidden.requests.size + hidden.looks + hidden.shots)
        for (words in listOf("go back", "ارجع", "stop now", "one more time", "open settings, no, I meant", "pizza")) {
            val rig = Rig()
            rig.partial(words)
            rig.pass(5000)
            assertEquals(words, 0, rig.requests.size + rig.looks + rig.shots)
        }
    }

    @Test fun muteStopAndNewWordsCancelTheRequest() {
        for (event in listOf<(Rig) -> Unit>({ it.cue.discard() }, { it.chat.stop() }, { it.chat.ask("stop") },
            { it.partial("open the pasta app") })) {
            val rig = Rig()
            rig.partial(phrases[0])
            rig.pass(500)
            event(rig)
            rig.pass(100)
            assertEquals(1, rig.cancelled)
            rig.pass(200)
            assertEquals(emptyList<String>(), rig.ran)
        }
    }

    @Test fun stoppingAfterTheFinalWordsCancelsTheAdoptedRequest() {
        val rig = Rig()
        rig.partial(phrases[0])
        rig.pass(500)
        rig.final(phrases[0])
        rig.pass(100)
        rig.chat.stop()
        rig.pass(10_000)
        assertEquals(1, rig.cancelled)
        assertEquals(1, rig.requests.size)
        assertEquals(emptyList<String>(), rig.ran)
    }

    @Test fun aCorrectionWhileTheAdoptedRequestRunsDropsItsStep() {
        val rig = Rig()
        rig.partial(phrases[0])
        rig.pass(500)
        rig.final(phrases[0])
        rig.pass(100)
        rig.chat.ask("no, open the pasta app")
        rig.pass(10_000)
        assertEquals(listOf("open \"no, open the pasta app\""), rig.ran)
    }

    @Test fun anEarlyFailureIsSilentAndTheFinalWordsAskAgain() {
        val rig = Rig()
        rig.failNext = true
        rig.partial(phrases[0])
        rig.pass(2000)
        assertEquals(0, rig.said.size)
        rig.final(phrases[0])
        rig.pass(10_000)
        assertEquals(1, rig.ran.size)
        assertEquals(listOf("done"), rig.said)
    }

    @Test fun onlySpacingAndOneFullStopMayDiffer() {
        assertEquals(EarlyCue.key("open  maps."), EarlyCue.key(" open maps"))
        for (other in listOf("open maps?", "open maps...", "Open maps", "open map", "do not open maps"))
            assertNotEquals(EarlyCue.key("open maps"), EarlyCue.key(other))
    }

    @Test fun warmingSendsOnlyTheHost() {
        assertEquals("https://api.example.com/", warmUrl(" https://api.example.com/v1/chat?key=x#y ").toString())
        assertEquals("https://example.com:8443/", warmUrl("https://example.com:8443/v1").toString())
        for (bad in listOf("http://example.com", "https://user:pw@example.com", "", "nonsense")) assertNull(bad, warmUrl(bad))
    }
}
