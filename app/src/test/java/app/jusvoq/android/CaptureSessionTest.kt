package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSessionTest {
    @Test fun controlCaptureRequiresAnActiveCall() {
        val owner = SessionAccess()
        assertTrue(owner.canCaptureFor(owner, active = true))
        assertFalse(owner.canCaptureFor(owner, active = false))
    }

    @Test fun identicalSettingsDoNotTransferAnOutstandingCapture() {
        val owner = SessionAccess()
        val replacement = owner.copy()
        assertEquals(owner, replacement)
        assertNotSame(owner, replacement)
        assertFalse(owner.canCaptureFor(replacement, active = true))
        assertTrue(replacement.canCaptureFor(replacement, active = true))
    }

    @Test fun previewAndPrivateSessionsCannotCaptureOrInheritFrames() {
        val control = SessionAccess()
        for (restricted in listOf(
            SessionAccess(preview = true),
            SessionAccess(restrictedPackage = "app.jusvoq.fixture"),
        )) {
            assertFalse(restricted.canCaptureFor(restricted, active = true))
            assertFalse(control.canCaptureFor(restricted, active = true))
            assertFalse(restricted.canCaptureFor(control, active = true))
        }
    }
}
