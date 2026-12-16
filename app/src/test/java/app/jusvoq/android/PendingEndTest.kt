package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class PendingEndTest {
    private val end = PendingEnd()

    @Test fun correctionDuringInferenceRejectsLateDecision() {
        val old = end.snapshot()
        end.invalidate()
        assertNull(end.schedule(old, null))
    }

    @Test fun takeoverAfterPostingInvalidatesChatAndLive() {
        for (id in listOf(null, "live")) {
            val pending = end.schedule(end.snapshot(), id)!!
            end.invalidate()
            assertFalse(end.consume(pending))
        }
    }

    @Test fun replacementCannotConsumeOldTicket() {
        val old = end.schedule(end.snapshot(), "old")!!
        end.invalidate()
        val fresh = end.schedule(end.snapshot(), "new")!!
        assertFalse(end.consume(old))
        assertFalse(PendingEnd().consume(fresh))
        assertTrue(end.consume(fresh))
        assertFalse(end.consume(fresh))
    }

    @Test fun onlyMatchingCancellationWithdrawsEnd() {
        val first = end.schedule(end.snapshot(), "first")!!
        end.cancel("other")
        assertNull(end.schedule(end.snapshot(), "duplicate"))
        assertTrue(end.consume(first))
        val next = end.schedule(end.snapshot(), "next")!!
        end.cancel("next")
        assertFalse(end.consume(next))
    }
}
