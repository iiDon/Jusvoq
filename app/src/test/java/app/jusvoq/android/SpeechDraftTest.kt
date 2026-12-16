package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class SpeechDraftTest {
    @Test fun classifiedSpeechPreservesOriginalTextAndCommandBoundaries() {
        val stop = SpeechDraft.Prepared("  STOP   NOW! ")
        assertTrue(stop.stop)
        assertFalse(stop.repeat)
        assertNull(stop.command)
        val repeat = SpeechDraft.Prepared("مَرّة أخرى.")
        assertTrue(repeat.repeat)
        assertFalse(repeat.stop)
        assertNull(repeat.command)
        val raw = "  افتح  إعدادات الشاشة! "
        val command = SpeechDraft.Prepared(raw)
        assertEquals(raw, command.text)
        assertEquals("settings display", command.command)
        assertFalse(command.stop || command.repeat)
        assertNull(QuickRequest.command(raw, guide = true))
    }

    @Test fun onlyFinalCanReachDispatchAndOnlyOnce() {
        var now = 100L
        val draft = SpeechDraft { now }
        val times = mutableListOf<Pair<Long, Boolean>>()
        draft.partial("open")
        draft.partial("open settings")
        now += 900
        val final = draft.finish("open settings")!!
        assertTrue(times.isEmpty())
        assertEquals("settings home", final.request.command)
        now += 8
        repeat(2) { final.firstDispatch { ms, reused -> times += ms to reused } }
        assertEquals(listOf(8L to true), times)
        assertNull(draft.finish("open settings"))
    }

    @Test fun correctionsDiscardEveryEarlierCandidate() {
        val draft = SpeechDraft { 0 }
        draft.partial("افتح إعدادات الشاشة")
        draft.partial("افتح إعدادات البطارية")
        val final = draft.finish("افتح إعدادات الشاشة")!!
        assertFalse(final.reused)
        assertEquals("settings display", final.request.command)

        val revised = SpeechDraft { 0 }
        revised.partial("go home")
        assertNull(revised.finish("go home tomorrow")!!.request.command)
    }

    @Test fun cancelledCycleCannotFinishAfterResuming() {
        val old = SpeechDraft { 0 }
        old.partial("scroll down")
        old.cancel()
        old.partial("وقف")
        assertNull(old.finish("scroll down"))
        assertNull(old.finish("وقف"))
        val fresh = SpeechDraft { 0 }
        assertFalse(fresh.finish("scroll down")!!.reused)
    }

    @Test fun checkModeAndWindowOnlyAtFinalInput() {
        var reads = 0
        val scroll = ScrollContext({ 0 }) { reads++; null }
        val draft = SpeechDraft { 0 }
        draft.partial("مرر تحت")
        val final = draft.finish("مرر تحت")!!
        assertTrue(final.reused)
        assertNull(scroll.begin(final.request, guide = true, busy = false))
        assertNull(scroll.begin(final.request, guide = false, busy = true))
        assertEquals(0, reads)
        assertEquals("scroll down", scroll.begin(final.request, guide = false, busy = false)?.line)
        assertEquals(1, reads)
    }

    @Test fun emptyOrUnknownResultsCannotReusePriorCommand() {
        val empty = SpeechDraft { 0 }
        empty.partial("stop")
        assertNull(empty.finish("  "))
        val unknown = SpeechDraft { 0 }
        unknown.partial("stop")
        unknown.partial("stop by tomorrow")
        val final = unknown.finish("stop by tomorrow")!!
        assertFalse(final.reused)
        assertFalse(final.request.stop)
    }
}
