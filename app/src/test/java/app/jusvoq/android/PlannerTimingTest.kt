package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PlannerTimingTest {
    private var time = 10L
    private val timing = PlannerTiming { time }
    private val samples = mutableListOf<PlannerTiming.Sample>()

    @Test fun firstActionOnlyAndNoChargeForPromptAssemblyOrLaterCommands() {
        measurePlannerTurn(timing, samples::add) {
            time += 5
            timing.observed()
            time += 30
            timing.requesting()
            time += 14
            timing.parsed()
            timing.queue()
            time += 2
            timing.acquire()
            time += 18
            timing.dispatch()
            time += 10
            timing.returned()
            time += 300
            timing.parsed()
            timing.queue()
            timing.acquire()
            timing.dispatch()
            timing.returned()
        }
        assertEquals(PlannerTiming.Sample(5, 14, 2, 10, PlannerTiming.Outcome.COMPLETE), samples.single())
    }

    @Test fun cancellationWhileQueuedKeepsMissingDurationsAndPropagates() {
        val stop = CancellationException("private")
        val caught = assertThrows(CancellationException::class.java) {
            measurePlannerTurn(timing, samples::add) {
                timing.observed()
                timing.requesting()
                timing.parsed()
                timing.queue()
                throw stop
            }
        }
        assertSame(stop, caught)
        assertEquals(PlannerTiming.Sample(0, 0, null, null, PlannerTiming.Outcome.CANCELLED), samples.single())
    }

    @Test fun handledAndThrownFailuresNeverLogPayloads() {
        measurePlannerTurn(timing, samples::add) { timing.reject() }
        assertThrows(IllegalStateException::class.java) {
            measurePlannerTurn(PlannerTiming { time }, samples::add) { error("private") }
        }
        assertEquals(List(2) { PlannerTiming.Sample(null, null, null, null, PlannerTiming.Outcome.FAILED) }, samples)
    }

    @Test fun disabledTimingDoesNotReport() {
        assertEquals(7, measurePlannerTurn(null, samples::add) { 7 })
        assertTrue(samples.isEmpty())
    }
}
