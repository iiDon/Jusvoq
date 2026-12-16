package app.jusvoq.android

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
}
