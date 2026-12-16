package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class PendingEndTest {
    private val end = PendingEnd()

    @Test fun stalePrivateLiveEndWithdrawsOnceUnlessAlreadyCancelled() {
        val session = SessionAccess(restrictedPackage = "fixture.selected")
        var epoch = Any()
        val withdrawn = mutableListOf<String>()
        fun schedule(id: String): PendingEnd.Ticket {
            val guard = ReadOnlyTurn(session, { session }) { epoch }
            return end.schedule(end.snapshot(), id, guard) { withdrawn += id }!!
        }
        val cancelled = schedule("cancelled")
        end.cancel("cancelled")
        val stale = schedule("stale")
        epoch = Any()
        assertFalse(end.consume(cancelled))
        assertFalse(end.consume(stale))
        assertFalse(end.consume(stale))
        assertTrue(end.consume(schedule("fresh")))
        assertEquals(listOf("stale"), withdrawn)
    }

    @Test fun privateChatEndRequiresTheOriginalWindowAtConsumption() {
        val session = SessionAccess(restrictedPackage = "fixture.selected")
        var epoch: Any? = Any()
        fun schedule(): PendingEnd.Ticket {
            val guard = ReadOnlyTurn(session, { session }) { epoch }
            guard.requireCurrent()
            return end.schedule(end.snapshot(), null, guard)!!
        }
        val switched = schedule()
        epoch = Any()
        assertFalse(end.consume(switched))
        assertFalse(end.consume(switched))
        val locked = schedule()
        epoch = null
        assertFalse(end.consume(locked))
        epoch = Any()
        assertTrue(end.consume(schedule()))
    }

    @Test fun localCorrectionRepliesOnceAndServerCancellationDoesNotReply() {
        var replies = 0
        end.schedule(end.snapshot(), "cancelled") { replies++ }
        end.cancel("cancelled")
        end.correct()
        assertEquals(0, replies)
        end.schedule(end.snapshot(), "active") { replies++ }
        end.correct()
        end.correct()
        assertEquals(1, replies)
    }

    @Test fun hangUpCapacityDoesNotAllowReplayingCancelledRequests() {
        val ids = LiveRequestIds(1)
        assertTrue(ids.claim("normal"))
        assertFalse(ids.claim("overflow"))
        assertTrue(ids.claim("cancelled", priority = true))
        assertFalse(ids.claim("cancelled", priority = true))
        assertTrue(ids.claim("end", priority = true))
    }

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
        assertTrue(end.owns("first"))
        assertFalse(end.owns("other"))
        end.cancel("other")
        assertNull(end.schedule(end.snapshot(), "duplicate"))
        assertTrue(end.consume(first))
        assertFalse(end.owns("first"))
        val next = end.schedule(end.snapshot(), "next")!!
        end.cancel("next")
        assertFalse(end.consume(next))
    }
}
