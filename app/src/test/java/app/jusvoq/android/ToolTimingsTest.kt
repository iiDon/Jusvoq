package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolTimingsTest {
    private var time = 0L
    private val window = ToolTimings(20) { time }

    private suspend fun record(ms: Long, ok: Boolean = true) {
        window.measure({ it }) { time += ms; ok }
    }

    @Test fun shortWindows() = runBlocking {
        assertEquals(ToolTimings.Summary(0, 0.0, 0, 0, 0), window.summary())
        record(3)
        assertEquals(ToolTimings.Summary(1, 3.0, 3, 0, 0), window.summary())
        record(2, false)
        assertEquals(ToolTimings.Summary(2, 2.5, 3, 1, 0), window.summary())
        record(9)
        assertEquals(ToolTimings.Summary(3, 3.0, 9, 1, 0), window.summary())
    }

    @Test fun oldestSampleEvictedAndNearestRankUsed() = runBlocking {
        record(100, false)
        for (ms in 20L downTo 1L) record(ms)
        assertEquals(ToolTimings.Summary(20, 10.5, 19, 0, 0), window.summary())
    }

    @Test fun cancellationPropagatesAndExcludesModelTime() = runBlocking {
        val cancelled = CancellationException("Stopped")
        try {
            window.measure<Unit>({ true }) {
                time += 4
                modelWait { time += 120 }
                modelWait { time += 80; throw cancelled }
            }
            error("Cancellation was swallowed")
        } catch (e: CancellationException) {
            assertEquals(cancelled.message, e.message)
        }
        assertEquals(ToolTimings.Summary(1, 4.0, 4, 0, 1), window.summary())
    }
}
