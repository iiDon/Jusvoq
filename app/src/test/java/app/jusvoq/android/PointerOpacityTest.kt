package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerOpacityTest {
    @Test fun rapidTapStartsANewRippleOnlyOnLanding() {
        val tap = TapRipple()
        tap.startFlight()
        tap.land(100)
        tap.land(110)
        assertEquals(.25f, tap.progress(230, true), 0f)
        tap.startFlight()
        assertEquals(-1f, tap.progress(231, true), 0f)
        tap.land(400)
        assertEquals(0f, tap.progress(400, true), 0f)
    }

    @Test fun gestureChangeOrReducedMotionCancelsPendingAndActiveRipples() {
        for (landed in listOf(false, true)) {
            for (reduced in listOf(false, true)) {
                val tap = TapRipple()
                tap.startFlight()
                if (landed) tap.land(100)
                if (reduced) assertEquals(-1f, tap.progress(120, false), 0f) else tap.clear()
                tap.land(130)
                assertEquals(-1f, tap.progress(140, true), 0f)
            }
        }
    }

    @Test fun thePointerLandsBeforeAFastPhoneChangesTheScreen() {
        assertEquals(90L, flightMs(0f))
        assertTrue(flightMs(400f) <= 160)
        assertEquals(210L, flightMs(3000f))
        assertTrue("seen from its first frame", pointerOpacity(0, 500, true) >= .3f)
    }

    @Test fun disabledAnimationIsFullyVisibleUntilExpiry() {
        assertEquals(1f, pointerOpacity(0, 120, false), 0f)
        assertEquals(1f, pointerOpacity(119, 1, false), 0f)
        assertEquals(0f, pointerOpacity(120, 0, false), 0f)
        assertEquals(0f, pointerOpacity(121, -1, false), 0f)
    }

    @Test fun animatedPointerRetainsEntranceAndExitFades() {
        assertEquals(.5f, pointerOpacity(30, 500, true), 0f)
        assertEquals(1f, pointerOpacity(500, 0, true), 0f)
        assertEquals(.5f, pointerOpacity(650, -150, true), 0f)
        assertEquals(0f, pointerOpacity(810, -310, true), 0f)
    }
}
