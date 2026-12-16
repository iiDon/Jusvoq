package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class PermissionRecoveryTest {
    @Test fun firstPromptAndDismissalRemainRetryable() {
        assertFalse(needsPermissionSettings(false, 0, false))
        assertFalse(needsPermissionSettings(false, 1, false))
        assertFalse(needsPermissionSettings(false, 2, true))
        assertFalse(needsPermissionSettings(false, 2, null))
    }

    @Test fun settingsRecoveryEndsAsSoonAsAccessIsGranted() {
        assertTrue(needsPermissionSettings(false, 2, false))
        assertFalse(needsPermissionSettings(true, 2, false))
    }
}
