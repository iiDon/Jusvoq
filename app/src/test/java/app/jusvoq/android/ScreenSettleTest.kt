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

    // ---- one moving part on a still page ----

    private fun page(vararg parts: Int, window: Int = 1, controls: Set<Int> = emptySet()) = Print(window, parts.toList(), controls)

    /** Time until the wait after a step ends. Something reports a change every 50 ms, like a video. */
    private fun settled(print: (Long) -> Print?): Long {
        val time = VirtualTime()
        var end = -1L
        CoroutineScope(time).launch {
            ScreenSettle.await({ time.now }, { time.now / 50 * 50 + 1 }, 0, contentReady = false, quiet = 250, max = 1_800) { print(time.now) }
            end = time.now
        }
        time.run()
        return end
    }

    @Test fun aMovingPartDoesNotCostTheWholeWait() {
        assertEquals("nothing moves", 550L, settled { page(1, 2, 3) })
        assertEquals("the time of a video", 625L, settled { page(1, it.toInt(), 3, controls = setOf(0)) })
        assertEquals("three moving texts", 625L, settled { page(it.toInt(), it.toInt() + 1, it.toInt() + 2, 3, 4, 5) })
    }

    @Test fun aPageThatStillChangesIsWaitedFor() {
        assertEquals("a list that moves", 1_800L, settled { t -> page(*IntArray(8) { it + t.toInt() }) })
        assertEquals("a button that moves", 1_800L, settled { page(1, it.toInt(), controls = setOf(1)) })
        assertEquals("rows that keep coming", 1_800L, settled { page(*IntArray(3 + (it / 75).toInt())) })
        assertEquals("another window each time", 1_800L, settled { page(1, 2, window = it.toInt()) })
        assertEquals("unreadable", 1_800L, settled { null })
        assertEquals("a text that arrives late starts the wait again", 700L, settled { page(1, if (it < 520) 0 else 9) })
        assertEquals("a new page and then only its clock", 775L, settled { t -> if (t < 520) page(*IntArray(8) { it }) else page(t.toInt(), *IntArray(7) { 50 + it }) })
    }

    // ---- the moment before a tap at a place ----

    private fun ready(event: (Long) -> Long, focus: (Long) -> Boolean = { true }, max: Long = ScreenSettle.READY, print: (Long) -> Print? = { page(1, 2) }): Triple<Boolean, Long, Int> {
        val time = VirtualTime()
        var reads = 0
        var result = Triple(false, -1L, 0)
        val clock = { 1_000 + time.now }
        CoroutineScope(time).launch {
            val waited = ScreenSettle.ready(clock, { event(clock()) }, { focus(clock()) }, max) { reads++; print(clock()) }
            result = Triple(waited, time.now, reads)
        }
        time.run()
        return result
    }

    @Test fun aStillPageIsTappedAtOnceWithoutReadingIt() {
        assertEquals(Triple(false, 0L, 0), ready(event = { 850 }))
    }

    @Test fun aPageThatJustChangedIsTappedWhenItHoldsStill() {
        assertEquals("its last change was a moment ago", Triple(true, 50L, 1), ready(event = { 900 }))
        assertEquals("events go on, but nothing moves", Triple(true, 100L, 3), ready(event = { it }))
        assertEquals("it slides in until 1200", Triple(true, 300L, 7), ready(event = { it }) { page(minOf(it, 1_200).toInt(), 2, controls = setOf(0)) })
        assertEquals("the old window still has the focus", 250L, ready(event = { 0 }, focus = { it >= 1_250 }).second)
        assertEquals("a video plays beside the button", 150L, ready(event = { it }) { page(1, it.toInt(), controls = setOf(0)) }.second)
    }

    @Test fun theWaitBeforeATapHasAnEnd() {
        for (never in listOf(ready(event = { it }) { page(it.toInt(), controls = setOf(0)) }, ready(event = { it }) { null }, ready(event = { 0 }, focus = { false })))
            assertEquals(ScreenSettle.READY, never.second)
        assertEquals(160L, ready(event = { it }, max = 160) { null }.second)
    }

    // ---- between two looks ----

    private fun change(seen: Long, at: Long, max: Long): Long {
        val time = VirtualTime()
        CoroutineScope(time).launch { ScreenSettle.change({ time.now }, { if (time.now >= at) maxOf(at, 1) else 0 }, seen, max) }
        time.run()
        return time.now
    }

    @Test fun aLookFollowsTheChangeInsteadOfASleep() {
        assertEquals("a change during the look", 40L, change(seen = 0, at = 0, max = 250))
        assertEquals(100L, change(seen = 0, at = 95, max = 250))
        assertEquals("nothing comes: as long as before", 250L, change(seen = 0, at = 9_999, max = 250))
        assertEquals("no time left", 10L, change(seen = 0, at = 9_999, max = 10))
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

    @Test fun theLastLookEndsWithThePageAndCostsNothingWhenItIsThere() {
        fun look(comes: Long): Pair<Boolean, Long> {
            val time = VirtualTime()
            var found = false
            CoroutineScope(time).launch { found = ScreenSettle.came({ time.now }) { time.now >= comes } }
            time.run()
            return found to time.now
        }
        assertEquals(true to 0L, look(0))
        assertEquals(true to 700L, look(680))
        assertEquals(false to ScreenSettle.LAST_LOOK, look(Long.MAX_VALUE))
    }

    @Test fun aPageThatNeverComesEndsAtTheDeadline() {
        arrived(leavesAt = Long.MAX_VALUE)
        assertEquals(false, result.first)
        assertEquals(1_300L, result.second)
        arrived(leavesAt = Long.MAX_VALUE, start = 1_900)
        assertEquals("no time left", 0L, result.second)
    }
}
