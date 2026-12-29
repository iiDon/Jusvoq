package app.jusvoq.android

import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable

/** A clock that jumps to the next event. Waits cost no real time, and every run gives the same numbers. */
@OptIn(InternalCoroutinesApi::class)
internal class VirtualTime : CoroutineDispatcher(), Delay {
    private class Event(val at: Long, val order: Long, val run: () -> Unit) { var dropped = false }

    private val events = PriorityQueue<Event>(compareBy<Event> { it.at }.thenBy { it.order })
    private var count = 0L
    var now = 0L
        private set

    /** Runs [block] after [ms]. The result cancels it. */
    fun later(ms: Long, block: () -> Unit): () -> Unit {
        val event = Event(now + ms.coerceAtLeast(0), count++, block).also(events::add)
        return { event.dropped = true }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) { later(0) { block.run() } }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val drop = later(timeMillis) { continuation.resumeWith(Result.success(Unit)) }
        continuation.invokeOnCancellation { drop() }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val drop = later(timeMillis) { block.run() }
        return DisposableHandle { drop() }
    }

    /** Runs everything that is due by [until] and moves the clock there. Without it, stops at the last event. */
    fun run(until: Long? = null) {
        while (true) {
            val next = events.peek()
            if (next == null || until != null && next.at > until) {
                if (until != null) now = until
                return
            }
            events.poll()
            if (next.dropped) continue
            now = next.at
            next.run()
        }
    }
}
