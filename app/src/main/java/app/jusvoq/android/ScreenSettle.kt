package app.jusvoq.android

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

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

    private const val TREE_FROM = 400L
    private const val POLL = 75L
    private const val STILL = 150L

    /**
     * Waits until the screen is quiet. An app that keeps sending events (a video, a spinner) is never quiet, so after
     * [TREE_FROM] ms the wait also ends once [print], the elements' fingerprint, has held still. A quiet screen has
     * normally returned by then and pays nothing for it. Nothing extends the wait past [max].
     */
    suspend fun await(
        now: () -> Long, latest: () -> Long, baseline: Long, contentReady: Boolean, quiet: Long, max: Long,
        print: (suspend () -> Int?)? = null,
    ) {
        val start = now()
        var last: Int? = null
        var since = start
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
            val seen = print()
            if (seen == null || seen != last) {
                last = seen
                since = asked
            } else if (asked - since >= STILL) return
            delay(minOf(POLL, (max - (now() - start)).coerceAtLeast(0)))
        }
    }
}
