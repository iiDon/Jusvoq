package app.jusvoq.android

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * What the active window showed at one moment, without its words. [parts]: a number for each named or usable element, in order.
 * [controls]: which of them can be pressed, typed into or scrolled.
 */
internal class Print(val window: Int, val parts: List<Int>, val controls: Set<Int> = emptySet()) {
    val hash get() = window * 31 + parts.hashCode()
}

/**
 * How long the screen has held still. A page can have something that never does, such as the time of a video or moving words. After its
 * first change such a part no longer counts, but only a few of them on a page that is mostly still, and never a control: a list that moves or loads is not still.
 */
internal class Motion {
    private var last: Print? = null
    private var since = 0L
    private val moving = HashSet<Int>()

    /** Milliseconds of stillness up to [at], or -1 while the screen is unreadable. */
    fun add(now: Print?, at: Long): Long {
        val before = last
        last = now
        if (now == null || before == null || now.window != before.window || now.parts.size != before.parts.size || now.controls != before.controls) {
            moving.clear()
            since = at
            return if (now == null) -1 else 0
        }
        val changed = now.parts.indices.filter { now.parts[it] != before.parts[it] }
        val calm = changed.all { it in moving }
        moving += changed.filter { it !in now.controls }
        if (moving.size > FEW || moving.size * 2 > now.parts.size) moving.clear()
        if (!calm) since = at
        return at - since
    }

    private companion object { const val FEW = 3 }
}

/** All timestamps use Android uptime. A positive result is the time until the next check. */
internal object ScreenSettle {
    fun nextDelay(
        start: Long,
        now: Long,
        baseline: Long,
        latest: Long,
        contentReady: Boolean,
        quiet: Long,
        max: Long,
    ): Long {
        val elapsed = now - start
        val budget = max - elapsed
        if (budget <= 0) return 0
        // No sign of a response yet. Keep the fallback for slow apps and silent controls.
        if (!contentReady && latest <= baseline && elapsed < 500) {
            return minOf(30, 500 - elapsed, budget)
        }
        // Later events extend the quiet window, never the overall deadline.
        val remaining = quiet - (now - maxOf(start, latest))
        return minOf(remaining.coerceAtLeast(0L), budget)
    }

    private const val ARRIVAL_POLL = 50L

    /**
     * After a page of another app was requested, a settled screen can still be the one being left: a slow page gives no
     * sign for a while. Waits only as long as [leaving] holds, and not past [end]. True when it had to wait and the
     * new page came, so that it still needs its own quiet moment.
     */
    suspend fun arrived(now: () -> Long, end: Long, leaving: () -> Boolean): Boolean {
        if (!leaving()) return false
        while (now() < end) {
            currentCoroutineContext().ensureActive()
            delay(ARRIVAL_POLL)
            if (!leaving()) return true
        }
        return false
    }

    /** How long a step that ran out of time looks once more before it says that it failed. */
    const val LAST_LOOK = 1_500L

    /** True as soon as [there] holds, false when it still does not after [max]. Costs nothing when it holds already. */
    suspend fun came(now: () -> Long, max: Long = LAST_LOOK, there: () -> Boolean): Boolean {
        val end = now() + max
        while (true) {
            currentCoroutineContext().ensureActive()
            if (there()) return true
            if (now() >= end) return false
            delay(ARRIVAL_POLL)
        }
    }

    private const val SHORTEST = 40L
    private const val STEP = 20L

    /**
     * Instead of a fixed sleep between two looks: ends when something on the screen reports a change after [seen], and at the
     * latest after [max]. Take [seen] before the look, so a change during it counts. A busy page is not read without a pause.
     */
    suspend fun change(now: () -> Long, latest: () -> Long, seen: Long, max: Long) {
        val end = now() + max
        delay(minOf(SHORTEST, max))
        while (now() < end && latest() <= seen) delay(minOf(STEP, end - now()))
    }

    private const val CALM = 150L
    private const val HELD = 100L
    private const val LOOK = 50L
    const val READY = 600L

    /**
     * Before a tap at a place on the screen. Such a tap hits whatever is there when it lands: on a page that moves that can be
     * something else, and while one window replaces another Android drops it. A press on an element needs none of this, because it goes
     * to that element wherever it is. Costs nothing when nothing changed for [CALM] ms and the window has the focus. Otherwise it waits
     * until [print] held still for [HELD] ms, at most [max]. It only waits: whether the target is still the right one is checked
     * afterwards. True when it had to wait.
     */
    suspend fun ready(now: () -> Long, latest: () -> Long, focused: () -> Boolean, max: Long = READY, print: () -> Print?): Boolean {
        val end = now() + max
        val motion = Motion()
        var waited = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val front = focused()
            if (front && now() - latest() >= CALM) return waited
            val still = motion.add(print(), now())
            if (front && still >= HELD || now() >= end) return waited
            delay(minOf(LOOK, end - now()))
            waited = true
        }
    }

    private const val TREE_FROM = 400L
    private const val POLL = 75L
    private const val STILL = 150L

    /**
     * Waits until the screen is quiet. An app that keeps sending events (a video, a spinner) is never quiet, so after
     * [TREE_FROM] ms the wait also ends once [print] has held still, see [Motion]. A quiet screen has
     * normally returned by then and pays nothing for it. Nothing extends the wait past [max].
     */
    suspend fun await(
        now: () -> Long, latest: () -> Long, baseline: Long, contentReady: Boolean, quiet: Long, max: Long,
        print: (suspend () -> Print?)? = null,
    ) {
        val start = now()
        val motion = Motion()
        while (true) {
            currentCoroutineContext().ensureActive()
            val remaining = nextDelay(start, now(), baseline, latest(), contentReady, quiet, max)
            if (remaining == 0L) return
            val elapsed = now() - start
            // Without any event yet, a still tree could just mean that the app has not answered.
            if (print == null || elapsed < TREE_FROM || (!contentReady && latest() <= baseline)) {
                delay(if (print == null || elapsed >= TREE_FROM) remaining else minOf(remaining, TREE_FROM - elapsed))
                continue
            }
            val asked = now()
            if (motion.add(print(), asked) >= STILL) return
            delay(minOf(POLL, (max - (now() - start)).coerceAtLeast(0)))
        }
    }
}
