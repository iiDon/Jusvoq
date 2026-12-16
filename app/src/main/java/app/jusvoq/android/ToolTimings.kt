package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

// Each concurrent invocation has its own clock, including callbacks from PhoneControl.
private class ToolClock(val now: () -> Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolClock>
    var modelMs = 0L
}

internal suspend fun <T> modelWait(block: suspend () -> T): T {
    val clock = currentCoroutineContext()[ToolClock] ?: return block()
    val start = clock.now()
    return try {
        block()
    } finally {
        clock.modelMs += clock.now() - start
    }
}

internal class ToolTimings(
    private val capacity: Int = 128,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    init { require(capacity > 0) }

    private enum class Outcome { SUCCESS, FAILURE, CANCELLED }
    private data class Sample(val ms: Long, val outcome: Outcome)
    private val samples = ArrayDeque<Sample>()

    data class Summary(
        val count: Int,
        val medianMs: Double,
        val p95Ms: Long,
        val failures: Int,
        val cancellations: Int,
    )

    suspend fun <T> measure(success: (T) -> Boolean, block: suspend () -> T): T {
        val clock = ToolClock(now)
        val start = now()
        var outcome = Outcome.FAILURE
        try {
            val result = withContext(clock) { block() }
            if (success(result)) outcome = Outcome.SUCCESS
            return result
        } catch (e: CancellationException) {
            outcome = Outcome.CANCELLED
            throw e
        } finally {
            val sample = Sample(now() - start - clock.modelMs, outcome)
            synchronized(samples) {
                if (samples.size == capacity) samples.removeFirst()
                samples.addLast(sample)
            }
        }
    }

    // Include all outcomes. Use the midpoint for even medians and nearest rank for p95.
    fun summary(): Summary {
        val snapshot = synchronized(samples) { samples.toList() }
        val n = snapshot.size
        if (n == 0) return Summary(0, 0.0, 0, 0, 0)
        val times = snapshot.map { it.ms }.sorted()
        return Summary(
            n,
            (times[(n - 1) / 2].toDouble() + times[n / 2]) / 2,
            times[n - 1 - n / 20],
            snapshot.count { it.outcome == Outcome.FAILURE },
            snapshot.count { it.outcome == Outcome.CANCELLED },
        )
    }
}
