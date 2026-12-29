package app.jusvoq.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionStateTest {
    @After fun reset() = Call.update { CallState() }

    @Test fun onlyTheAssistantIsCaptionedAndANewRequestClearsIt() {
        Call.update { CallState(phase = Phase.Listening) }
        Call.transcript(true, "open settings")
        assertEquals("", Call.state.value.caption)
        Call.transcript(false, "Opening ")
        Call.transcript(false, "Settings")
        assertEquals("Opening Settings", Call.state.value.caption)
        Call.transcript(true, "thanks")
        assertEquals("", Call.state.value.caption)
        assertEquals(listOf("open settings", "Opening Settings", "thanks"), Call.state.value.lines.map { it.text })
        Call.update { it.copy(silent = true) }
        Call.transcript(false, "hidden")
        assertEquals("", Call.state.value.caption)
    }

    @Test fun staysWhileTalkingThenLeavesAfterAReadableTime() {
        val c = CaptionState()
        assertEquals(CaptionState.HOLD, c.update("Hello", talking = true, hidden = false))
        assertNull(c.update("Hello", talking = true, hidden = false))
        assertEquals(CaptionState.readingTime("Hello"), c.update("Hello", talking = false, hidden = false))
        assertNull("other state changes must not extend it", c.update("Hello", talking = false, hidden = false))
        c.clear()
        assertNull(c.update("Hello", talking = false, hidden = false))
        assertEquals("", c.shown)
        c.update("", talking = false, hidden = false)
        c.update("Hello", talking = false, hidden = false)
        assertEquals("the same reply to a new request shows again", "Hello", c.shown)
        assertEquals(CaptionState.HOLD, c.update("", talking = false, hidden = false))
        assertEquals("", c.shown)
        assertTrue(CaptionState.readingTime("a".repeat(100)) > CaptionState.readingTime("short"))
    }

    @Test fun aReplyFinishedInsideTheAppDoesNotReturnLater() {
        val c = CaptionState()
        assertNull(c.update("Seen", talking = false, hidden = true))
        assertNull(c.update("Seen", talking = false, hidden = false))
        assertEquals("", c.shown)
        c.update("Still talking", talking = true, hidden = true)
        c.update("Still talking", talking = true, hidden = false)
        assertEquals("Still talking", c.shown)
        c.update("Still talking", talking = true, hidden = true)
        assertEquals("", c.shown)
    }

    @Test fun keepsTheNewestWholeWords() {
        assertEquals("one two", CaptionState.newest("one two") { it.length <= 9 })
        assertEquals("…two three", CaptionState.newest("one two three") { it.length <= 10 })
        assertEquals("…three", CaptionState.newest("one two three") { it.length <= 9 })
        assertEquals("…6789", CaptionState.newest("0123456789") { it.length <= 5 })
    }

    @Test fun directionFollowsMostOfTheReply() {
        assertTrue(CaptionState.rtl("Wi-Fi شغال الآن"))
        assertFalse(CaptionState.rtl("Opened الإعدادات for you"))
        assertFalse(CaptionState.rtl("123"))
    }
}
