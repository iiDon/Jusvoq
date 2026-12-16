package app.jusvoq.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadOnlyTurnTest {
    private val selected = SessionAccess(restrictedPackage = "fixture.selected")

    @Test fun liveObservationBelongsToTheOriginalSocketAndWindow() {
        val socket = Any()
        var epoch = Any()
        val guard = ReadOnlyTurn(selected, { selected }) { epoch }
        val original = JSONObject().put("screen", "fixture marker").put("ok", true)
        assertSame(original, guard.liveResult(socket, socket, original))
        assertNull(guard.liveResult(socket, Any(), original))
        assertNull(guard.liveResult(null, socket, original))
        epoch = Any()
        val hidden = requireNotNull(guard.liveResult(socket, socket, original))
        assertEquals(2, hidden.length())
        assertFalse(hidden.getBoolean("ok"))
        assertEquals("Screen unavailable", hidden.getString("screen"))
        assertNull(guard.liveResult(socket, Any(), original))
    }

    @Test fun previewObservationDoesNotCrossReconnectOrSessionReplacement() {
        val original = SessionAccess(preview = true)
        var active = original
        val guard = ReadOnlyTurn(original, { active }) { error("unexpected window lookup") }
        val socket = Any()
        val reply = JSONObject().put("screen", "fixture marker")
        assertNull(guard.liveResult(socket, Any(), reply))
        active = original.copy()
        assertEquals("Screen unavailable", guard.liveResult(socket, socket, reply)?.getString("screen"))
    }

    @Test fun switchingAwayInvalidatesDelayedResultsAndRetries() {
        var epoch = Any()
        val guard = ReadOnlyTurn(selected, { selected }) { epoch }
        guard.requireCurrent()
        epoch = Any()
        assertThrows(ActionFailed::class.java) { guard.requireCurrent() }
        assertFalse(guard.valid())
        assertTrue(ReadOnlyTurn(selected, { selected }) { epoch }.valid())
    }

    @Test fun lockedOrDisconnectedWindowCannotPublishOrRetry() {
        val epoch = Any()
        var active: Any? = epoch
        val guard = ReadOnlyTurn(selected, { selected }) { active }
        active = null
        assertFalse(guard.valid())
        val locked = ReadOnlyTurn(selected, { selected }) { active }
        active = epoch
        assertFalse(guard.valid())
        assertFalse(locked.valid())
    }

    @Test fun previewDoesNotDependOnOneWindowButRejectsNewSession() {
        val preview = SessionAccess(preview = true)
        var current: SessionAccess? = preview
        val guard = ReadOnlyTurn(preview, { current }) { error("unexpected screen lookup") }
        guard.requireCurrent()
        current = preview.copy()
        assertFalse(guard.valid())
        current = null
        assertFalse(ReadOnlyTurn(selected, { current }) { Any() }.valid())
    }
}
