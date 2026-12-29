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

/** Issue #75. A finished reply is spoken before anything is saved, but never before the privacy check. */
class SpeakFirstTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(override val readOnly: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val events = mutableListOf<String>()
        val requests = mutableListOf<String>()
        var window = Any()
        var onReply: () -> Unit = {}
        var steps = ArrayDeque<JSONArray>()
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { events += "saved at ${time.now}" },
            object : ChatSettings {
                override val guide = false
                override val english = true
                override val quiet = false
                override val silent = false
                override val drawing = false
            }, { events += "spoke at ${time.now}: $it" }, {}, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(restrictedPackage = "app.one".takeIf { readOnly })
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        override fun readOnlyGuard() = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { window } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override suspend fun run(call: ToolCall): JSONObject = JSONObject().put("ok", true).also { events += "ran ${call.name}" }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String): String { delay(3000); return "what the user said" }
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            onReply()
            val parts = steps.removeFirstOrNull() ?: JSONArray().put(JSONObject().put("text", "The answer."))
            return Turn(JSONObject().put("role", "model").put("parts", parts), "fake")
        }
    }

    @Test fun theReplyIsSpokenBeforeTheTranscriptAndTheSave() {
        val rig = Rig()
        rig.chat.hear(ByteArray(1280))
        rig.time.run()
        assertEquals(listOf("spoke at 0: The answer.", "saved at 3000"), rig.events)
        assertEquals("the conversation keeps its order", listOf("what the user said", "The answer."),
            Call.state.value.lines.map { it.text })
    }

    @Test fun aPrivateReplyIsNotSpokenAfterItsWindowChanged() {
        val rig = Rig(readOnly = true)
        rig.onReply = { rig.window = Any() }
        rig.chat.ask("what is this?")
        rig.time.run()
        assertEquals(emptyList<String>(), rig.events)
        assertFalse(Call.state.value.lines.any { "answer" in it.text })
        val current = Rig(readOnly = true)
        current.chat.ask("what is this?")
        current.time.run()
        assertEquals("spoken, never saved", listOf("spoke at 0: The answer."), current.events)
    }

    @Test fun textNextToAToolCallIsNeverSpoken() {
        val rig = Rig()
        rig.steps += JSONArray().put(JSONObject().put("text", "Done, it is on."))
            .put(JSONObject().put("functionCall", JSONObject().put("id", "1").put("name", "screen").put("args", JSONObject())))
        rig.chat.ask("is it on?")
        rig.time.run()
        assertEquals(listOf("ran screen", "spoke at 0: The answer.", "saved at 0"), rig.events)
    }

    @Test fun theModelLearnsThatAReplyWasCutShort() {
        val rig = Rig()
        rig.chat.ask("first question")
        rig.time.run()
        rig.chat.cutShort("Some other reply.")
        rig.chat.ask("second question")
        rig.time.run()
        assertFalse(Chat.CUT in rig.requests.last())
        rig.chat.cutShort("The answer.")
        rig.chat.ask("third question")
        rig.time.run()
        assertTrue("The answer." + Chat.CUT in rig.requests.last())
    }
}
