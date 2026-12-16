package app.jusvoq.android

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AssistancePolicyTest {
    private val enabled = AssistancePolicy(guide = false, drawing = true, silent = false, remember = true)
    private fun tools() = JSONArray("""[
        {"name":"act"},{"name":"draw"},{"name":"find","parameters":{"properties":{"target":{},"mark":{},"label":{}}}},
        {"name":"remember"},{"name":"forget"},{"name":"say"},{"name":"task"},{"name":"check"},{"name":"screen"}
    ]""")

    private fun names(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).getString("name") }

    @Test fun noDrawingEvenThroughActionBatches() {
        val policy = enabled.copy(drawing = false)
        for (line in listOf("circle #42", "answer \"Hi\"", "text #9 \"hello\"", "highlight #3", "step 1 #2")) {
            assertNotNull(line, policy.refusal(Lines.parse(line)))
        }
        val declarations = policy.declarations(tools(), false)
        assertFalse("draw" in names(declarations))
        val props = declarations.getJSONObject(1).getJSONObject("parameters").getJSONObject("properties")
        assertEquals(listOf("target"), props.keys().asSequence().toList())
        assertFalse(policy.guidance().contains("mark=circle"))
        assertNull(policy.refusal(Lines.parse("click #1")))
    }

    @Test fun showBeforeChanging() {
        val prompt = enabled.guidance()
        assertTrue("mark=circle" in prompt)
        assertTrue("About me" in prompt)
        assertTrue("settings about" in prompt)
        assertTrue("Stop before activating" in prompt)
    }

    @Test fun guideModeDoesNotNavigateOrDelegate() {
        val guide = enabled.copy(guide = true)
        for (verb in Lines.ACTING) assertNotNull(verb, guide.refusal(Command(verb)))
        assertNull(guide.refusal(Lines.parse("circle #4")))
        assertTrue(names(guide.declarations(tools(), false)).none { it in setOf("act", "task") })
        assertFalse("settings about" in guide.guidance())
    }

    @Test fun silentStillAllowsVisualGuidance() {
        val mode = enabled.copy(silent = true, remember = false)
        assertNotNull(mode.refusal(Lines.parse("say \"hello\"")))
        assertNotNull(mode.refusal(Lines.parse("answer \"hello\"")))
        assertNull(mode.refusal(Lines.parse("arrow #1")))
        assertEquals(listOf("act", "draw", "find", "screen"), names(mode.declarations(tools(), true)))
        assertFalse("say" in names(mode.declarations(tools(), false)))
    }

    @Test fun noVisionRejectsCoordinateFallbacksAcrossCommands() {
        for (line in listOf("click 240 800", "drag #5 20 90", "arrow 50 50 60 60", "press screenshot")) {
            val command = Lines.parse(line)
            assertNotNull(line, enabled.refusal(command, vision = false))
            assertNull(line, enabled.refusal(command, vision = true))
        }
        for (line in listOf("click #3", "circle #9", "scroll down")) {
            assertNull(line, enabled.refusal(Lines.parse(line), vision = false))
        }
    }

    @Test fun switchingToControlRestoresSearchCapabilities() {
        val catalog = Agent.toolCatalog()
        val original = catalog.toString()
        enabled.copy(guide = true, drawing = false).declarations(catalog, text = true, vision = false)
        assertEquals(original, catalog.toString())
        val full = enabled.declarations(catalog, text = false)
        val find = full.getJSONObject(names(full).indexOf("find"))
        val props = find.getJSONObject("parameters").getJSONObject("properties")
        for (key in listOf("mark", "label", "list")) assertTrue(key, props.has(key))
    }

    @Test fun settingsAllowListAndStrictDirection() {
        assertEquals("home", Lines.parse("settings").text)
        for (page in Lines.SETTINGS) {
            val c = Lines.parse("settings $page")
            assertTrue(c.acts)
            assertEquals(page, c.text)
        }
        for (line in listOf("settings arbitrary", "settings wifi click", "scroll diagonally", "scroll #4 here")) {
            assertThrows(BadLine::class.java) { Lines.parse(line) }
        }
    }

    @Test fun doNotGuessOrTrustLongButtonLabels() {
        assertNull(Rules.pick("Send", listOf("Send", "Send")))
        assertTrue(Rules.isSend("Send message to " + "a".repeat(90)))
        assertTrue(Rules.needsConfirm("Delete " + "x".repeat(100), ""))
        assertTrue(Rules.needsConfirm("السماح", ""))
        assertTrue(Rules.needsConfirm("Allow", ""))
    }
}
