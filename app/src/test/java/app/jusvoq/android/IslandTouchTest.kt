package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class IslandTouchTest {
    @Test fun collapsedControlHasAtLeast48DpAcrossDensities() {
        for (density in listOf(.75f, 1f, 1.5f, 2.625f, 4f)) {
            assertEquals(24f * density, islandTouchHalfHeight(37f * density, density, true), 0f)
        }
    }

    @Test fun expandedAndTransitioningControlsKeepTheirVisualBounds() {
        assertEquals(55f, islandTouchHalfHeight(110f, 2f, false), 0f)
        assertEquals(55f, islandTouchHalfHeight(110f, 2f, true), 0f)
        assertEquals(37f, islandTouchHalfHeight(74f, 2f, false), 0f)
    }
}
