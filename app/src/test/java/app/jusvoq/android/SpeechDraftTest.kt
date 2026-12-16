package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class SpeechDraftTest {
    private enum class Outcome { CORRECTION, REVISED_PARTIAL, QUALIFIER, BLANK, CANCEL }

    @Test fun oneHundredBilingualCorrectionsAndCancellations() {
        // Ten actionable partials per language, each followed by five recognition outcomes.
        data class Phrase(
            val en: String, val ar: String, val command: String? = null,
            val stop: Boolean = false, val repeat: Boolean = false
        )
        val phrases = listOf(
            Phrase("go home", "ارجع للشاشة الرئيسية", "press home"),
            Phrase("open settings", "افتح الإعدادات", "settings home"),
            Phrase("open display settings", "افتح إعدادات الشاشة", "settings display"),
            Phrase("open battery settings", "افتح إعدادات البطارية", "settings battery"),
            Phrase("open Bluetooth settings", "افتح إعدادات البلوتوث", "settings bluetooth"),
            Phrase("open Wi-Fi settings", "افتح إعدادات الواي فاي", "settings wifi"),
            Phrase("scroll up", "مرر فوق", "scroll up"),
            Phrase("scroll down", "مرر تحت", "scroll down"),
            Phrase("STOP NOW!", "وَقّف!", stop = true),
            Phrase("one more time", "مَرّة أخرى.", repeat = true)
        )
        var trials = 0
        for (arabic in listOf(false, true)) {
            fun Phrase.text() = if (arabic) ar else en
            phrases.forEachIndexed { index, original ->
                val early = original.text()
                val corrected = phrases[(index + 1) % phrases.size]
                val revised = corrected.text()
                for (outcome in Outcome.entries) {
                    val case = "$early / $outcome"
                    trials++
                    var clockReads = 0
                    val draft = SpeechDraft { (++clockReads).toLong() }
                    draft.partial(early.substringBefore(' '))
                    draft.partial(early)
                    draft.partial(early)
                    if (outcome == Outcome.REVISED_PARTIAL) draft.partial(revised)
                    assertEquals(case, 0, clockReads)

                    if (outcome == Outcome.CANCEL || outcome == Outcome.BLANK) {
                        if (outcome == Outcome.CANCEL) draft.cancel() else assertNull(case, draft.finish("  "))
                        draft.partial(revised)
                        assertNull(case, draft.finish(early))
                        assertNull(case, draft.finish(revised))
                        continue
                    }

                    val qualified = outcome == Outcome.QUALIFIER
                    val text = if (qualified) early + (if (arabic) " بكرة" else " tomorrow") else revised
                    val final = checkNotNull(draft.finish(text)) { case }
                    assertEquals(case, text, final.request.text)
                    assertEquals(case, outcome == Outcome.REVISED_PARTIAL, final.reused)
                    assertEquals(case, if (qualified) null else corrected.command, final.request.command)
                    assertEquals(case, !qualified && corrected.stop, final.request.stop)
                    assertEquals(case, !qualified && corrected.repeat, final.request.repeat)
                    var reports = 0
                    repeat(2) { final.firstDispatch { _, _ -> reports++ } }
                    assertEquals(case, 1, reports)
                    assertNull(case, draft.finish(early))
                    assertNull(case, draft.finish(text))
                }
            }
        }
        assertEquals(100, trials)
    }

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
