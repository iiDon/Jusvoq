package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

    private var result = Triple(false, 0L, 0)
    private fun arrived(leavesAt: Long, end: Long = 1_800, start: Long = 500) {
        val time = VirtualTime()
        var looks = 0
        val clock = { start + time.now }
        CoroutineScope(time).launch {
            val waited = ScreenSettle.arrived(clock, end) { looks++; clock() < leavesAt }
            result = Triple(waited, time.now, looks)
        }
        time.run()
    }

    @Test fun aPageThatIsAlreadyThereCostsOneLookAndNoTime() {
        arrived(leavesAt = 400)
        assertEquals(Triple(false, 0L, 1), result)
    }

    @Test fun aSlowPageIsWaitedForAndThenSettles() {
        arrived(leavesAt = 1_120)
        assertEquals(true, result.first)
        assertEquals(650L, result.second)
    }

    @Test fun aPageThatNeverComesEndsAtTheDeadline() {
        arrived(leavesAt = Long.MAX_VALUE)
        assertEquals(false, result.first)
        assertEquals(1_300L, result.second)
        arrived(leavesAt = Long.MAX_VALUE, start = 1_900)
        assertEquals("no time left", 0L, result.second)
    }
}
