package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class ReadOnlyToolsTest {
    @Test fun screenAndHangupOnly() {
        val tools = ReadOnlyTools.declarations(Agent.toolCatalog())
        assertEquals(listOf("screen", "end_call"), (0 until tools.length()).map { tools.getJSONObject(it).getString("name") })
        for (name in listOf("act", "draw", "find", "settings", "find_contact", "remember", "forget", "task", "say", "check", "other"))
            assertFalse(name, ReadOnlyTools.allowed(name))
    }

    @Test fun unavailableScreensDoNotEvenReadLabels() {
        val access = SessionAccess(restrictedPackage = "selected")
        assertEquals("title", ReadOnlyTools.screen(access, access, "selected") { "title" })
        for ((current, name) in listOf(access to "", access to "foreign", access.copy() to "selected"))
            assertEquals("Screen unavailable", ReadOnlyTools.screen(access, current, name) { error("private labels accessed") })
    }

    @Test fun instructionsDoNotIncludeIdentifiersOrGrantExecution() {
        val app = SessionAccess(restrictedPackage = "PRIVATE-PACKAGE")
        for (english in listOf(false, true)) {
            val preview = ReadOnlyTools.prompt(SessionAccess(preview = true), english)
            assertTrue("numbered sequence" in preview && "sensitive" in preview && "fresh request" in preview)
            val privatePrompt = ReadOnlyTools.prompt(app, english)
            assertTrue("selected app" in privatePrompt)
            assertFalse("PRIVATE-PACKAGE" in privatePrompt)
        }
    }
}
