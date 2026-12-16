package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackSnapshotTest {
    @Test fun transientRootOnlyWaitsAfterBack() {
        val missing = Snapshot("", emptyList(), "", "", missingRoot = true)
        assertFalse(missing.readyForResponse(afterBack = true))
        assertTrue(missing.readyForResponse(afterBack = false))
        assertTrue(missing.hidden)
    }

    @Test fun explicitHiddenSnapshotsRemainImmediate() {
        for (note in listOf("Locked", "Session changed", "Selected app unavailable", "Jusvoq is open", "")) {
            val hidden = Snapshot("", emptyList(), "", note)
            assertTrue(hidden.readyForResponse(afterBack = true))
            assertTrue(hidden.readyForResponse(afterBack = false))
        }
    }

    @Test fun visibleButEmptyScreensKeepTheirExistingWait() {
        val loading = Snapshot("fixture", emptyList(), "", "")
        assertFalse(loading.readyForResponse(afterBack = false))
        assertFalse(loading.readyForResponse(afterBack = true))
    }
}
