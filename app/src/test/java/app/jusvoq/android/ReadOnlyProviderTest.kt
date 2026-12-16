package app.jusvoq.android

import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inspect serialized fixture requests locally. Never send them or print their contents. */
class ReadOnlyProviderTest {
    private val selected = "fixture.selected"
    private val other = "fixture.unrelated"
    private val access = SessionAccess(restrictedPackage = selected)
    private val forbidden = listOf(selected, other, "FOREIGN_LABEL", "OLD_LABEL", "FIXTURE_JPEG",
        "inline_data", "inlineData", "image/jpeg", "image_url")

    private fun checkWire(body: JSONObject, expected: String) {
        val wire = body.toString()
        assertEquals(0, forbidden.count { it in wire })
        assertTrue(expected in wire)
    }

    private fun checkTools(body: JSONObject) {
        val tools = body.getJSONArray("tools")
        val declarations = tools.getJSONObject(0).optJSONArray("functionDeclarations")
        if (declarations != null) assertEquals(1, tools.length())
        val entries = declarations ?: tools
        assertEquals(2, entries.length())
        val names = (0 until entries.length()).map { i ->
            val entry = entries.getJSONObject(i)
            val tool = entry.optJSONObject("function") ?: entry
            val schema = tool.optJSONObject("parameters") ?: tool.optJSONObject("input_schema")
            if (declarations == null) assertTrue(schema != null)
            if (schema != null) {
                assertEquals("object", schema.getString("type"))
                assertEquals(0, schema.getJSONObject("properties").length())
                assertFalse(schema.has("required"))
            }
            tool.getString("name")
        }
        assertTrue(names.toSet() == setOf("screen", "end_call"))
    }

    private fun turn(role: String, part: JSONObject) =
        Turn(JSONObject().put("role", role).put("parts", JSONArray().put(part)), null)

    private fun observation(id: String, screen: String): List<Turn> {
        fun tool() = JSONObject().put("name", "screen").put("id", id)
        val result = JSONObject().put("ok", true).put("screen", screen)
        return listOf(
            turn("model", JSONObject().put("functionCall", tool().put("args", JSONObject()))),
            turn("user", JSONObject().put("functionResponse", tool().put("response", result))),
        )
    }

    @Test fun typedObservationsExpireWithoutRemovingUserText() {
        fun request(text: String, observation: String): Turn {
            val content = turn("user", JSONObject().put("text", text)).content
            return Turn(content, null, observation)
        }
        val initial = request("[the screen now] literal user words", "[the screen now]\nOLD_LABEL")
        val corrected = request("Actually show the language", "[updated request, use the current screen]\nScreen unavailable")
        val returned = request("Try again", "[the screen now]\nFRESH_LABEL")
        fun bodies(turns: List<Turn>): List<JSONObject> {
            val payload = JSONObject(geminiRequest("Read only", turns, JSONArray(), null, "fixture", false, false))
            return listOf(payload) + listOf("openai", "anthropic").map { kind ->
                val adapter = PlannerProvider(kind, "https://fixture.invalid/v1", "fixture", false)
                val buffer = Buffer()
                requireNotNull(adapter.request(payload, "fixture").body).writeTo(buffer)
                JSONObject(buffer.readUtf8())
            }
        }
        bodies(listOf(initial)).forEach { assertTrue(it.toString().contains("OLD_LABEL")) }
        bodies(listOf(initial, corrected)).forEach {
            checkWire(it, "Screen unavailable")
            assertTrue("literal user words" in it.toString())
        }
        bodies(listOf(initial, corrected, returned)).forEach {
            checkWire(it, "FRESH_LABEL")
            assertFalse("Screen unavailable" in it.toString())
            assertTrue("Actually show the language" in it.toString())
        }
        assertEquals(1, initial.content.getJSONArray("parts").length())
    }

    @Test fun chatRefreshesScreenAfterSwitchAndDropsPreviousToolResults() {
        val prior = listOf(turn("user", JSONObject().put("text", "Read screen"))) +
            observation("previous", ReadOnlyTools.screen(access, access, selected) { "OLD_LABEL" })
        var rejectedReads = 0
        for ((current, app) in listOf(access to other, access to "", access.copy() to selected, access to selected)) {
            val allowed = current === access && app == selected
            val screen = ReadOnlyTools.screen(access, current, app) {
                if (allowed) "عنوان ظاهر" else {
                    rejectedReads++
                    "FOREIGN_LABEL"
                }
            }
            val expected = if (allowed) "عنوان ظاهر" else "Screen unavailable"
            val turns = prior + observation("current", screen)
            // Read-only capture returns null even with the global vision preference enabled.
            for (vision in listOf(true, false)) {
                val payload = JSONObject(geminiRequest(
                    ReadOnlyTools.prompt(access, english = false), turns, ReadOnlyTools.declarations(Agent.toolCatalog()),
                    if (vision) null else "FIXTURE_JPEG", "fixture", vision, medium = false,
                ))
                checkWire(payload, expected)
                checkTools(payload)
                for (kind in listOf("openai", "anthropic")) {
                    val adapter = PlannerProvider(kind, "https://fixture.invalid/v1", "fixture", vision)
                    val buffer = Buffer()
                    requireNotNull(adapter.request(payload, "fixture").body).writeTo(buffer)
                    val body = JSONObject(buffer.readUtf8())
                    checkWire(body, expected)
                    checkTools(body)
                }
            }
        }
        assertEquals(0, rejectedReads)
    }

    @Test fun liveReconnectPreservesReadOnlySchemaAndRedactsForeignLabels() {
        val call = ToolCall("current", "screen", JSONObject())
        for (handle in listOf(null, "fixture-resume")) {
            val setup = JSONObject(LiveProtocol.setup("fixture", ReadOnlyTools.prompt(access, english = true),
                ReadOnlyTools.declarations(Agent.toolCatalog()), "MINIMAL", handle)).getJSONObject("setup")
            checkTools(setup)
            checkWire(setup, "Read-only session")
            val app = if (handle == null) other else selected
            val screen = ReadOnlyTools.screen(access, access, app) {
                if (app == selected) "Visible title" else "FOREIGN_LABEL"
            }
            val response = JSONObject().put("ok", true).put("screen", screen)
            checkWire(JSONObject(LiveProtocol.toolResult(call, response)),
                if (app == selected) "Visible title" else "Screen unavailable")
        }
    }
}
