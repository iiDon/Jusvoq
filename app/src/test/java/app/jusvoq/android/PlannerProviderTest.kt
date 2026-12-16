package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlannerProviderTest {
    private fun openAI(base: String = "https://planner.example/v1", vision: Boolean = true) =
        PlannerProvider("openai", base, "example", vision)

    private val claude = PlannerProvider("anthropic", "https://planner.example/v1/", "example", true)
    private val request = JSONObject(
        """
        {
          "systemInstruction":{"parts":[{"text":"system rules"}]},
          "contents":[{"role":"user","parts":[
            {"text":"وين الإعدادات؟"},
            {"inline_data":{"mime_type":"image/jpeg","data":"image-data"}}
          ]}],
          "tools":[{"functionDeclarations":[{"name":"screen","description":"Read screen"}]}]
        }
        """
    )

    private fun nextTurn(answer: JSONObject) {
        request.getJSONArray("contents").put(answer).put(JSONObject(
            """{"role":"user","parts":[{"functionResponse":{"name":"screen","id":"c1","response":{"screen":"new screen"}}}]}"""
        ))
    }

    @Test fun openAIToolRoundTrip() {
        val provider = openAI()
        val answer = provider.decode(JSONObject(
            """{"choices":[{"finish_reason":"tool_calls","message":{"content":null,"reasoning_content":"private",
            "tool_calls":[{"type":"function","id":"c1","function":{"name":"screen","arguments":"{}"}}]}}]}"""
        ))
        assertEquals(1, answer.getJSONArray("parts").length())
        assertFalse(answer.getJSONArray("parts").toString().contains("private"))
        nextTurn(answer)
        val payload = provider.encode(request)
        val messages = payload.getJSONArray("messages")
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        val input = messages.getJSONObject(1).getJSONArray("content")
        assertEquals("وين الإعدادات؟", input.getJSONObject(0).getString("text"))
        assertEquals("data:image/jpeg;base64,image-data", input.getJSONObject(1).getJSONObject("image_url").getString("url"))
        assertEquals("private", messages.getJSONObject(2).getString("reasoning_content"))
        assertEquals("c1", messages.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals("tool", messages.getJSONObject(3).getString("role"))
        assertEquals("c1", messages.getJSONObject(3).getString("tool_call_id"))
    }

    @Test fun claudeToolRoundTrip() {
        val answer = claude.decode(JSONObject(
            """{"stop_reason":"tool_use","content":[{"type":"tool_use","id":"c1","name":"screen","input":{}}]}"""
        ))
        nextTurn(answer)
        val payload = claude.encode(request)
        val messages = payload.getJSONArray("messages")
        assertEquals("system rules", payload.getString("system"))
        assertEquals("object", payload.getJSONArray("tools").getJSONObject(0).getJSONObject("input_schema").getString("type"))
        assertEquals("image", messages.getJSONObject(0).getJSONArray("content").getJSONObject(1).getString("type"))
        val result = messages.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("c1", result.getString("tool_use_id"))
    }

    @Test fun unsupportedAudioNeverLeaves() {
        request.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            .getJSONObject(1).getJSONObject("inline_data").put("mime_type", "audio/wav")
        for (provider in listOf(openAI(), claude)) {
            assertThrows(ActionFailed::class.java) { provider.encode(request) }
        }
    }

    @Test fun excludesScreenshotsForTextOnlyModels() {
        val payload = openAI(vision = false).encode(request).toString()
        assertFalse(payload.contains("image-data"))
        assertTrue(payload.contains("وين الإعدادات؟"))
    }

    @Test fun credentialsStayInAppropriateHeaders() {
        val req = openAI("https://planner.example/v1/chat/completions/").request(request, "placeholder")
        assertEquals("https://planner.example/v1/chat/completions", req.url.toString())
        assertEquals("Bearer placeholder", req.header("Authorization"))
        assertNull(req.header("x-api-key"))
        val other = claude.request(request, "placeholder")
        assertEquals("https://planner.example/v1/messages", other.url.toString())
        assertEquals("placeholder", other.header("x-api-key"))
        assertNull(other.header("Authorization"))
    }

    @Test fun rejectsInvalidOrAmbiguousEndpoints() {
        for (url in listOf("http://planner.example", "https://user@planner.example",
            "https://planner.example?key=x", "https://planner.example#id", "invalid")) {
            assertThrows(ActionFailed::class.java) { openAI(url).request(request, "placeholder") }
        }
    }

    private val openText = """{"finish_reason":"stop","message":{"content":"press home\n"}}"""
    private val claudeText = """{"type":"text","text":"press home\n"}"""
    private val openTool = """{"id":"a","function":{"name":"screen","arguments":"{}"}}"""
    private val claudeTool = """{"type":"tool_use","id":"a","name":"screen","input":{}}"""

    private fun assertRejected(provider: PlannerProvider, body: String, allowTools: Boolean = true) {
        assertThrows(ActionFailed::class.java) { provider.decodeBody(body, allowTools) }
    }

    @Test fun malformedSiblingCannotReleasePlannerText() {
        for (bad in listOf("null", "42", """{"type":"unknown"}""", """{"type":"text","text":false}""")) {
            assertRejected(claude, """{"stop_reason":"end_turn","content":[$claudeText,$bad]}""")
            assertRejected(openAI(), """{"choices":[$openText,$bad]}""")
        }
        assertRejected(openAI(), """{"choices":[$openText],"error":{"code":429}}""")
        assertRejected(openAI(), """{"choices":[{"finish_reason":"stop","message":{"content":"press home\n","tool_calls":false}}]}""")
        assertRejected(claude, """{"stop_reason":"tool_use","content":[$claudeText]}""")
        assertRejected(openAI(), """{"choices":[$openText]}""".replace("stop", "tool_calls"))
    }

    @Test fun textCompletionCannotAuthorizeToolCalls() {
        for (reason in listOf("end_turn", "stop_sequence")) {
            assertRejected(claude, """{"stop_reason":"$reason","content":[$claudeText,$claudeTool]}""")
            val text = claude.decodeBody("""{"stop_reason":"$reason","content":[$claudeText]}""", true)
            assertEquals(1, text.getJSONArray("parts").length())
        }
        fun reply(calls: String) = """{"choices":[{"finish_reason":"stop","message":{"content":"done","tool_calls":$calls}}]}"""
        assertRejected(openAI(), reply("[$openTool]"))
        for (empty in listOf("null", "[]")) {
            val parts = openAI().decodeBody(reply(empty), true).getJSONArray("parts")
            assertEquals("done", parts.getJSONObject(0).getString("text"))
        }
    }

    @Test fun onlyAssistantMessagesCanSupplyActionsWhenRoleIsPresent() {
        fun open(role: Any) = JSONObject("""{"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[$openTool]}}]}""")
            .apply { getJSONArray("choices").getJSONObject(0).getJSONObject("message").put("role", role) }
        fun anthropic(role: Any) = JSONObject("""{"stop_reason":"tool_use","content":[$claudeTool]}""").put("role", role)
        for (role in listOf("user", "tool", "system", "", JSONObject.NULL, true)) {
            assertRejected(openAI(), open(role).toString())
            assertRejected(claude, anthropic(role).toString())
        }
        assertEquals(1, openAI().decode(open("assistant")).getJSONArray("parts").length())
        assertEquals(1, claude.decode(anthropic("assistant")).getJSONArray("parts").length())
    }

    @Test fun refusalOrUnexpectedChoiceCannotReleaseActions() {
        fun reply(index: String, refusal: String) =
            """{"choices":[{"index":$index,"finish_reason":"tool_calls","message":{"refusal":$refusal,"tool_calls":[$openTool]}}]}"""
        for (refusal in listOf("\"declined\"", "false", "{}")) assertRejected(openAI(), reply("0", refusal))
        for (index in listOf("1", "null", "\"0\"")) assertRejected(openAI(), reply(index, "null"))
        for (refusal in listOf("null", "\"\"")) {
            assertEquals(1, openAI().decodeBody(reply("0", refusal), true).getJSONArray("parts").length())
        }
        assertRejected(openAI(), """{"choices":[{"finish_reason":"stop","message":{"content":"press home","refusal":"blocked"}}]}""", false)
    }

    @Test fun completeLookingPrefixCannotHideTrailingData() {
        for ((provider, body) in listOf(
            openAI() to """{"choices":[$openText]}""",
            claude to """{"stop_reason":"end_turn","content":[$claudeText]}""",
        )) {
            for (tail in listOf("{}", "\n{", "\u0000", "extra")) assertRejected(provider, body + tail)
            val parts = provider.decodeBody(body + "\r\n ", allowTools = false).getJSONArray("parts")
            assertEquals("press home\n", parts.getJSONObject(0).getString("text"))
        }
    }

    @Test fun malformedToolCannotReleaseAnEarlierValidCall() {
        val second = openTool.replace("\"a\"", "\"b\"")
        for (bad in listOf("null", second.replace("{}", "{}{}"), second.replace("\"{}\"", "{}"),
            second.replace("\"b\"", "12"), second.replace("\"screen\"", "false"))) {
            assertRejected(openAI(), """{"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[$openTool,$bad]}}]}""")
        }
        for (bad in listOf("null", """{"type":"tool_use","id":"b","name":"screen","input":42}""")) {
            assertRejected(claude, """{"stop_reason":"tool_use","content":[$claudeTool,$bad]}""")
        }
    }

    @Test fun textOnlyPlannerCannotConsumeTextBesideAnUnrequestedTool() {
        val message = """{"content":"press home\n","tool_calls":[$openTool]}"""
        val open = """{"choices":[{"finish_reason":"tool_calls","message":$message}]}"""
        val anthropic = """{"stop_reason":"tool_use","content":[$claudeText,$claudeTool]}"""
        for ((provider, body) in listOf(openAI() to open, claude to anthropic)) {
            assertRejected(provider, body, allowTools = false)
            assertEquals(2, provider.decodeBody(body, allowTools = true).getJSONArray("parts").length())
        }
    }

    @Test fun privateThinkingNeverBecomesAPlannerLine() {
        val thinking = """{"type":"thinking","thinking":"private"},{"type":"redacted_thinking","data":"hidden"}"""
        val body = """{"stop_reason":"end_turn","content":[$thinking,$claudeText]}"""
        val parts = claude.decodeBody(body, allowTools = false).getJSONArray("parts")
        assertEquals(1, parts.length())
        assertEquals("press home\n", parts.getJSONObject(0).getString("text"))
    }

    @Test fun rejectsTruncatedCalls() {
        assertThrows(ActionFailed::class.java) {
            claude.decode(JSONObject("""{"stop_reason":"max_tokens","content":[{"type":"tool_use","id":"c1","name":"act","input":{}}]}"""))
        }
        assertThrows(ActionFailed::class.java) {
            openAI().decode(JSONObject("""{"choices":[{"finish_reason":"length","message":{"content":"partial"}}]}"""))
        }
    }
}
