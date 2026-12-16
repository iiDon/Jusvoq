package app.jusvoq.android

import kotlinx.coroutines.CancellationException

/** One delegated turn, limited to the first parsed line and first executable command. */
internal class PlannerTiming(private val now: () -> Long) {
    enum class Outcome { COMPLETE, FAILED, CANCELLED }

    data class Sample(
        val observationMs: Long?,
        val firstCommandMs: Long?,
        val lockMs: Long?,
        val executorMs: Long?,
        val outcome: Outcome,
    )

    private val start = now()
    private var observation: Long? = null
    @Volatile private var requested: Long? = null
    private var firstCommand: Long? = null
    private var queued: Long? = null
    private var lock: Long? = null
    private var dispatched: Long? = null
    private var executor: Long? = null
    private var failed = false

    fun observed() { observation = now() - start }
    fun requesting() { requested = now() }
    fun parsed() {
        if (firstCommand == null) firstCommand = requested?.let { now() - it }
    }

    fun queue() { if (queued == null) queued = now() }
    fun acquire() { if (lock == null) lock = queued?.let { now() - it } }
    fun dispatch() { if (dispatched == null) dispatched = now() }
    fun returned() { if (executor == null) executor = dispatched?.let { now() - it } }
    fun reject() { failed = true }

    fun sample(outcome: Outcome) = Sample(
        observation, firstCommand, lock, executor,
        if (outcome == Outcome.COMPLETE && failed) Outcome.FAILED else outcome,
    )
}

internal inline fun <T> measurePlannerTurn(
    timing: PlannerTiming?,
    report: (PlannerTiming.Sample) -> Unit,
    block: () -> T,
): T {
    if (timing == null) return block()
    var outcome = PlannerTiming.Outcome.FAILED
    try {
        val result = block()
        outcome = PlannerTiming.Outcome.COMPLETE
        return result
    } catch (e: CancellationException) {
        outcome = PlannerTiming.Outcome.CANCELLED
        throw e
    } finally {
        report(timing.sample(outcome))
    }
}
