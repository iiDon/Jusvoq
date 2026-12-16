package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenSettleTest {
    private fun waitAt(elapsed: Long, latest: Long = 800, ready: Boolean = false) =
        ScreenSettle.nextDelay(1000, 1000 + elapsed, 800, latest, ready, 250, 1800)

    @Test fun changeDuringGestureStillGetsFullQuietWindow() {
        assertEquals(250L, waitAt(0, latest = 990))
        assertEquals(0L, waitAt(250, latest = 990))
    }

    @Test fun verifiedForegroundContentDoesNotRequireAnotherEvent() {
        assertEquals(250L, waitAt(0, ready = true))
        assertEquals(0L, waitAt(250, ready = true))
    }

    @Test fun missingResponseKeepsFallback() {
        assertEquals(1L, waitAt(499))
        assertEquals(0L, waitAt(500))
    }

    @Test fun laterChangeResetsQuietTimeButNeverExtendsDeadline() {
        assertEquals(230L, waitAt(500, latest = 1480))
        assertEquals(0L, waitAt(730, latest = 1480))
        assertEquals(10L, waitAt(1790, latest = 2790))
        assertEquals(0L, waitAt(1800, latest = 2800))
    }
}
