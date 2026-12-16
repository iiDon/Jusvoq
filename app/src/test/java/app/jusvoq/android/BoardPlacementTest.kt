package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class BoardPlacementTest {
    @Test fun scrollingKeepsTheSameSideUntilItLeavesTheScreen() {
        val costs = listOf(0f, 5f, 2f, 9f)
        fun label(previous: Int, top: Int) = choosePlacement(
            costs.indices, previous, fits = { it != 0 || top >= 40 }, covered = costs::get,
        )
        assertEquals(0, label(-1, 80))
        assertEquals(0, label(0, 40))
        assertEquals(2, label(0, 39))
        assertEquals(2, label(2, 41))
    }

    @Test fun arrowUsesAnAvailableCornerEvenIfItCoversMoreContent() {
        val costs = listOf(0f, 1f, 2f, 3f, 4f, 5f)
        assertEquals(5, choosePlacement(costs.indices, 0, fits = { it == 5 }, covered = costs::get))
        assertEquals(1, choosePlacement(costs.indices, -1, fits = { it > 0 }, covered = costs::get))
    }

    @Test fun smallViewportKeepsAStableFallbackWhenNothingFits() {
        val costs = listOf(3f, 1f, 2f)
        assertEquals(1, choosePlacement(costs.indices, -1, fits = { false }, covered = costs::get))
        assertEquals(2, choosePlacement(costs.indices, 2, fits = { false }, covered = costs::get))
    }
}
