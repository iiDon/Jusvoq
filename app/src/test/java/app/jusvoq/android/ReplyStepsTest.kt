package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. Several steps from one reply, and the wait after each. */
class ReplyStepsTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(private val calls: List<Pair<String, String>>) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<String>()
        val lastFlags = mutableListOf<Boolean?>()
        val requests = mutableListOf<List<Turn>>()
        var onRun: (String) -> JSONObject? = { null }
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, {}, {}, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess()
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        override val readOnly = false
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "fresh look"
        override suspend fun picture(): String? = null
        override suspend fun run(call: ToolCall): JSONObject {
            ran += call.id
            val last = currentCoroutineContext()[ReplySteps]?.last
            lastFlags += last
            return onRun(call.id) ?: JSONObject().put("ok", true).also { if (last == true) it.put("screen", "after") }
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit) = JSONObject()
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns
            val parts = JSONArray()
            if (requests.size > 1) parts.put(JSONObject().put("text", "done"))
            else calls.forEach { (id, name) ->
                parts.put(JSONObject().put("functionCall", JSONObject().put("id", id).put("name", name).put("args", JSONObject())))
            }
            return Turn(JSONObject().put("role", "model").put("parts", parts), "fake")
        }
        fun ask() { chat.ask("fill in the form"); time.run() }
        /** What the model reads back, in call order. */
        fun results() = requests[1].last().content.getJSONArray("parts").let { parts ->
            (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("functionResponse")?.getJSONObject("response") }
        }
    }

    private val three = listOf("a" to "act", "b" to "act", "c" to "act")

    @Test fun oneReplyRunsInOrderAndOnlyItsLastStepLooks() {
        val rig = Rig(three)
        rig.ask()
        assertEquals(listOf("a", "b", "c"), rig.ran)
        assertEquals(listOf(false, false, true), rig.lastFlags)
        assertEquals(2, rig.requests.size)
        assertEquals(listOf(false, false, true), rig.results().map { it.has("screen") })
    }

    @Test fun theFirstFailureStopsTheRest() {
        for (failure in listOf(JSONObject().put("ok", false).put("error", "refused").put("screen", "now"),
            JSONObject().put("ok", true).put("found", false).put("screen", "now"))) {
            val rig = Rig(three)
            rig.onRun = { id -> failure.takeIf { id == "b" } }
            rig.ask()
            assertEquals(listOf("a", "b"), rig.ran)
            assertTrue("Not executed" in rig.results()[2].getString("error"))
        }
    }

    @Test fun aCorrectionStopsTheRestAndTheModelStillSeesTheScreen() {
        val rig = Rig(three)
        rig.onRun = { rig.chat.ask("no, clear the form"); null }
        rig.ask()
        assertEquals(listOf("a"), rig.ran)
        assertEquals("fresh look", rig.results().last().getString("screen"))
        assertTrue("clear the form" in rig.requests[1].last().content.toString())
    }

    @Test fun stoppingBetweenStepsRunsNothingMore() {
        val rig = Rig(three)
        rig.onRun = { rig.chat.stop(); null }
        rig.ask()
        assertEquals(listOf("a"), rig.ran)
        assertEquals(1, rig.requests.size)
    }

    @Test fun anAnswerTheModelMustReadAndHangUpAreNeverFollowedByAStep() {
        val contact = Rig(listOf("a" to "find_contact", "b" to "act"))
        contact.ask()
        assertEquals(listOf("a"), contact.ran)
        val end = Rig(listOf("a" to "act", "b" to "end_call"))
        end.ask()
        assertEquals(emptyList<String>(), end.ran)
    }

    // ---- stale targets ----

    private fun seen(window: Boolean = true, label: String = "Next", editable: Boolean = false, same: Int = 1) =
        ReplySteps.Seen(window, label, editable, same)

    private fun after(first: String, second: String, changed: Boolean, item: ReplySteps.Seen? = seen()): String? {
        val steps = ReplySteps()
        assertNull(steps.refusal(Lines.parse(first), { 1 }) { item })
        return steps.refusal(Lines.parse(second), { if (changed) 2 else 1 }) { item }
    }

    @Test fun aLaterTargetIsCheckedAgainOnceTheScreenChanged() {
        assertNull(after("click #1", "click #2", changed = false, item = seen(window = false)))
        assertNull(after("click #1", "click 10 10", changed = false))
        assertNull("still the same unique button", after("click #1", "click #2", changed = true))
        assertNull(after("click #1", "type #2 \"x\"", changed = true, item = seen(label = "", editable = true)))
        assertNull("resolved on the current screen", after("click #1", "click @\"Next\"", changed = true))
        assertNull(after("click #1", "press back", changed = true))
        for (item in listOf(seen(window = false), seen(label = ""), seen(same = 2), seen(same = 0)))
            assertNotNull(after("click #1", "click #2", changed = true, item = item))
        assertNotNull(after("click #1", "click 10 10", changed = true))
        assertNotNull(after("click #1", "drag 10 10 10 500", changed = true))
    }

    @Test fun aMovedListOutdatesEveryNumber() {
        for (first in listOf("scroll down", "scroll left #4", "drag 10 10 10 500"))
            assertNotNull(first, after(first, "click #2", changed = true))
    }

    @Test fun aSearchMayScrollItsOwnListButOutdatesThePlan() {
        val steps = ReplySteps()
        steps.searching = true
        var print = 1
        repeat(3) { assertNull(steps.refusal(Lines.parse("scroll left #4"), { print++ }) { seen() }) }
        steps.searching = false
        assertNotNull(steps.refusal(Lines.parse("click #2"), { print }) { seen() })
    }

    @Test fun aSingleCommandNeverReadsTheScreenForThis() {
        val steps = ReplySteps().apply { more = false }
        assertNull(steps.refusal(Lines.parse("click #1"), { error("no read needed") }) { null })
    }

    @Test fun aSuccessfulStepSkipsItsLookButAFailureNeverDoes() = runBlocking {
        val ok = actionBatch(listOf("click #1"), { "screen" }, lookAfterSuccess = false) { "done" }
        assertFalse(ok.has("screen"))
        val bad = actionBatch(listOf("click #1"), { "screen" }, lookAfterSuccess = false) { throw ActionFailed("no") }
        assertEquals("screen", bad.getString("screen"))
    }

    // ---- settle ----

    private fun settle(latest: (Long) -> Long, tree: ((Long) -> Int?)?): Long {
        val time = VirtualTime()
        time.run(1000)
        var end = -1L
        CoroutineScope(SupervisorJob() + time).launch {
            ScreenSettle.await({ time.now }, { latest(time.now) }, 900, false, 250, 1800, tree?.let { read -> { read(time.now)?.let { Print(1, listOf(it)) } } })
            end = time.now
        }
        time.run()
        return end - 1000
    }

    @Test fun aBusyScreenWithAStillTreeReturnsEarly() {
        assertEquals(1800L, settle({ it }, null))
        assertEquals(550L, settle({ it }, { 7 }))
    }

    @Test fun aMovingOrUnreadableTreeKeepsTheUpperBound() {
        assertEquals(1800L, settle({ it }, { it.toInt() }))
        assertEquals(1800L, settle({ it }, { null }))
    }

    @Test fun aQuietOrSilentScreenNeverReadsTheTree() {
        assertEquals(370L, settle({ minOf(it, 1120) }, { error("unexpected read") }))
        assertEquals(500L, settle({ 900 }, { error("unexpected read") }))
    }

    // ---- local commands ----

    @Test fun shortNavigationWordsAreCommandsOnlyAsTheWholeUtterance() {
        for ((command, words) in mapOf(
            "press back" to listOf("Back", "go back.", "ارجع", "رجوع", "ارجع ورا", "ارجع للخلف"),
            "press home" to listOf("home screen", "الشاشة الرئيسية", "روح للشاشة الرئيسية"),
            "scroll down" to listOf("page down", "انزل تحت", "انزل لتحت"),
            "scroll up" to listOf("page up", "اطلع فوق"),
        )) for (text in words) {
            assertEquals(text, command, QuickRequest.command(text, false))
            assertNull(text, QuickRequest.command(text, true))
            assertTrue(text, SpeechDraft.Prepared("$text...").unfinished)
        }
        for (text in listOf("go back to the first photo", "back up my photos", "call him back", "go back?", "ارجع اتصل فيه",
            "لا ترجع", "ارجع للصفحة الأولى", "انزل", "نزل التطبيق", "home", "add it to my home screen", "stop that", "stop the timer",
            "وقف المؤقت")) {
            assertNull(text, QuickRequest.command(text, false))
            assertFalse(text, QuickRequest.stop(text))
        }
        for (text in listOf("أوقف", "خلاص وقف", "وقف خلاص", "لا تكمل")) assertTrue(text, QuickRequest.stop(text))
    }
}
