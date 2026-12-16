package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class ReadOnlyTurnTest {
    private val selected = SessionAccess(restrictedPackage = "fixture.selected")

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
