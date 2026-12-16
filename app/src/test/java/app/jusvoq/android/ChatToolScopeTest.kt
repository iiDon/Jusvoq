package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatToolScopeTest {
    private val catalog = JSONArray().apply {
        for (name in listOf("settings", "screen", "task", "check", "say", "draw", "remember", "end_call")) {
            put(JSONObject().put("name", name))
        }
    }
    private val policy = AssistancePolicy(guide = false, drawing = false, silent = false, remember = false)
    private val scope = ChatToolScope(policy.declarations(catalog, text = true))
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
        val guide = ChatToolScope(policy.copy(guide = true).declarations(catalog, text = true))
        val preview = ChatToolScope(ReadOnlyTools.declarations(catalog))
        for (restricted in listOf(guide, preview)) {
            assertFalse(restricted.accepts(calls("settings")))
            assertTrue(restricted.accepts(calls("screen")))
            assertTrue(restricted.accepts(calls("end_call")))
        }
    }
}
