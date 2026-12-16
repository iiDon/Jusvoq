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

    @Test fun rejectsTruncatedCalls() {
        assertThrows(ActionFailed::class.java) {
            claude.decode(JSONObject("""{"stop_reason":"max_tokens","content":[{"type":"tool_use","id":"c1","name":"act","input":{}}]}"""))
        }
        assertThrows(ActionFailed::class.java) {
            openAI().decode(JSONObject("""{"choices":[{"finish_reason":"length","message":{"content":"partial"}}]}"""))
        }
    }
}
