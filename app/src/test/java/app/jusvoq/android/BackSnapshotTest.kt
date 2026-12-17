package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackSnapshotTest {
    @Test fun hiddenSnapshotsDiscardCollectedTextAndNeverReadRows() {
        val rows = object : AbstractList<Element>() {
            override val size = 1
            override fun get(index: Int): Element = error("Hidden row accessed")
        }
        for (owner in listOf("", "   ")) {
            val snapshot = Snapshot(owner, rows, "sensitive fixture", "")
            assertTrue(snapshot.hidden)
            assertTrue(snapshot.app.isEmpty())
            assertTrue(snapshot.texts.isEmpty())
            assertTrue(snapshot.elements.isEmpty())
            assertTrue(snapshot.describe().startsWith("app: \n(Private or hidden screen."))
        }
    }

    @Test fun transientRootOnlyWaitsAfterNavigation() {
        val missing = Snapshot("", emptyList(), "", "", missingRoot = true)
        assertFalse(missing.readyForResponse(afterNavigation = true))
        assertTrue(missing.readyForResponse(afterNavigation = false))
        assertTrue(missing.hidden)
    }

    @Test fun explicitHiddenSnapshotsRemainImmediate() {
        for (note in listOf("Locked", "Session changed", "Selected app unavailable", "Jusvoq is open", "")) {
            val hidden = Snapshot("", emptyList(), "", note)
            assertTrue(hidden.readyForResponse(afterNavigation = true))
            assertTrue(hidden.readyForResponse(afterNavigation = false))
        }
    }

    @Test fun visibleButEmptyScreensKeepTheirExistingWait() {
        val loading = Snapshot("fixture", emptyList(), "", "")
        assertFalse(loading.readyForResponse(afterNavigation = false))
        assertFalse(loading.readyForResponse(afterNavigation = true))
    }
}
