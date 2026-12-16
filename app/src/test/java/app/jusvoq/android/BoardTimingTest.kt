package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class BoardTimingTest {
    @Test fun permanentInkOnlyPollsWhenAnchored() {
        assertEquals(Long.MAX_VALUE, nextMarkCheck(false, true, true, 0))
        assertEquals(80L, nextMarkCheck(true, true, false, 0))
    }

    @Test fun staticInkWakesInsideFadeThenAtExpiry() {
        assertEquals(9501L, nextMarkCheck(false, false, true, 10000))
        assertEquals(1L, nextMarkCheck(false, false, true, 500))
        assertEquals(499L, nextMarkCheck(false, false, true, 499))
        assertEquals(10000L, nextMarkCheck(false, false, false, 10000))
    }

    @Test fun anchorChecksNeverDelayFadeOrExpiry() {
        assertEquals(80L, nextMarkCheck(true, false, true, 9000))
        assertEquals(11L, nextMarkCheck(true, false, true, 510))
        assertEquals(4L, nextMarkCheck(true, false, false, 4))
    }
}
