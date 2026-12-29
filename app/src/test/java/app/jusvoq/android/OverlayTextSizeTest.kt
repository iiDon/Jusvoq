package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTextSizeTest {
    @Test fun islandWordsGrowOnlyAsFarAsTheyFit() {
        assertEquals(1f, islandTextScale(0.85f), 0f)
        assertEquals(1f, islandTextScale(1f), 0f)
        assertEquals(1.15f, islandTextScale(1.15f), 0f)
        assertEquals(1.3f, islandTextScale(2f), 0f)
    }

    @Test fun pointerWaitsPastAFullReplyAtEveryTextSize() {
        for (density in listOf(1f, 2.625f, 4f)) {
            assertEquals(Pointer.HOME_DP * density, pointerHome(density, 15f * density), 0.01f)
            assertEquals(Pointer.HOME_DP * density, pointerHome(density, 12f * density), 0.01f) // smaller text keeps the place
            for (scale in listOf(1.3f, 1.6f, 2f)) {
                val clearance = pointerHome(density, 15f * scale * density) - threeLines(density, scale)
                val usual = pointerHome(density, 15f * density) - threeLines(density, 1f)
                assertTrue("$density $scale", clearance >= usual - 0.01f)
                val line = 15 * 1.9f * scale * density
                val sites = pointerHome(density, 15f * scale * density, sites = true) - threeLines(density, scale) - line
                assertTrue("with sites $density $scale", sites >= usual - 0.01f)
            }
        }
    }

    /** Bottom of a three line reply, with the tall Arabic line spacing of about 1.9 times the text size. */
    private fun threeLines(density: Float, scale: Float) = (28 + 3 * 15 * 1.9f * scale) * density
}
