package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolScopeTest {
    private val catalog = JSONArray().apply {
        for (name in listOf("settings", "screen", "task", "check", "say", "draw", "remember", "end_call")) {
            put(JSONObject().put("name", name))
        }
    }
    private val policy = AssistancePolicy(guide = false, drawing = false, silent = false, remember = false)
    private val scope = ToolScope(policy.declarations(catalog, text = true))
    private fun calls(vararg names: String) = names.map { JSONObject().put("name", it) }

    @Test fun undeclaredSiblingBlocksTheEntireBatchInEitherOrder() {
        for (name in listOf("task", "check", "say", "draw", "remember", "unknown")) {
            assertFalse(scope.accepts(calls(name)))
            assertFalse(scope.accepts(calls("settings", name)))
            assertFalse(scope.accepts(calls(name, "settings")))
        }
        assertTrue(scope.accepts(calls("settings", "screen")))
        assertTrue(scope.accepts(emptyList()))
    }

    @Test fun hangUpMustBeTheOnlyCall() {
        assertTrue(scope.accepts(calls("end_call")))
        for (name in listOf("settings", "task", "screen", "end_call")) {
            assertFalse(scope.accepts(calls(name, "end_call")))
            assertFalse(scope.accepts(calls("end_call", name)))
        }
    }

    @Test fun guideAndReadOnlyUseOnlyTheirOwnDeclarations() {
        val guide = ToolScope(policy.copy(guide = true).declarations(catalog, text = true))
        val preview = ToolScope(ReadOnlyTools.declarations(catalog))
        for (restricted in listOf(guide, preview)) {
            assertFalse(restricted.accepts(calls("settings")))
            assertTrue(restricted.accepts(calls("screen")))
            assertTrue(restricted.accepts(calls("end_call")))
        }
    }

    @Test fun liveStopRequiresAnOfferedTaskAndHangUpMustStandAlone() {
        val live = ToolScope(policy.declarations(catalog, text = false))
        val preview = ToolScope(ReadOnlyTools.declarations(catalog))
        val stop = ToolCall("1", "task", JSONObject().put("op", "stop"))
        val end = ToolCall("2", "end_call", JSONObject())
        val screen = ToolCall("3", "screen", JSONObject())
        assertTrue(live.acceptsLive(listOf(stop)))
        assertFalse(preview.acceptsLive(listOf(stop)))
        for (session in listOf(live, preview)) {
            assertFalse(session.acceptsLive(listOf(screen, end)))
            assertFalse(session.acceptsLive(listOf(end, stop)))
            assertTrue(session.acceptsLive(listOf(end)))
        }
    }
}
