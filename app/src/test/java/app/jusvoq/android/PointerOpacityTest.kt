package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class PointerOpacityTest {
    @Test fun disabledAnimationIsFullyVisibleUntilExpiry() {
        assertEquals(1f, pointerOpacity(0, 120, false), 0f)
        assertEquals(1f, pointerOpacity(119, 1, false), 0f)
        assertEquals(0f, pointerOpacity(120, 0, false), 0f)
        assertEquals(0f, pointerOpacity(121, -1, false), 0f)
    }

    @Test fun animatedPointerRetainsEntranceAndExitFades() {
        assertEquals(.5f, pointerOpacity(80, 500, true), 0f)
        assertEquals(1f, pointerOpacity(500, 0, true), 0f)
        assertEquals(.5f, pointerOpacity(650, -150, true), 0f)
        assertEquals(0f, pointerOpacity(810, -310, true), 0f)
    }
}
