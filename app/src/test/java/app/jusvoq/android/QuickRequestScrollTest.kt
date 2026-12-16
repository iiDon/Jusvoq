package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class QuickRequestScrollTest {
    private var time = 0L
    private val first = ScrollWindow("app", 1, Any())
    private var active: ScrollWindow? = first
    private val context = ScrollContext({ time }, { active })

    private fun begin(text: String) = context.begin(text, guide = false, busy = false)
    private fun scroll() = context.finish(begin("scroll down")!!, true)

    @Test fun missingContextAsksNeutrallyInTheSelectedLanguageAndReplyMode() {
        assertNull(begin("again"))
        val voice = QuickRequest.clarification(english = true, quiet = false, silent = false, busy = false)!!
        assertEquals("What would you like me to do?", voice.text)
        assertTrue(voice.speak)
        val written = QuickRequest.clarification(english = false, quiet = true, silent = false, busy = false)!!
        assertEquals("وش تبغاني أسوي؟", written.text)
        assertFalse(written.speak)
    }

    @Test fun silentModeAndOngoingTasksSuppressClarification() {
        for (quiet in listOf(true, false)) {
            assertNull(QuickRequest.clarification(true, quiet, silent = true, busy = false))
            assertNull(QuickRequest.clarification(false, quiet, silent = false, busy = true))
        }
    }

    @Test fun unobservableSwipesNeverArmRepeats() {
        val empty = emptyList<Int>()
        val rows = listOf(120, 240)
        for ((before, after) in listOf(empty to empty, empty to rows, rows to empty, rows to rows, rows to rows.reversed())) {
            for (followUp in listOf("again", "مرة ثانية")) {
                val step = begin("مرر تحت")!!
                val receipt = ScrollReceipt.vertical("down", before, after)
                context.finish(step, step.verified(receipt))
                assertNull(begin(followUp))
            }
        }
        val step = begin("scroll up")!!
        assertFalse(step.verified(null))
        assertFalse(step.verified(ScrollReceipt.confirmed("down")))
        context.finish(step, step.verified(ScrollReceipt.vertical("up", rows, listOf(195, 315))))
        assertEquals("scroll up", begin("مرة ثانية")!!.line)
    }

    @Test fun repeatsOnlyTheLastSuccessfulDirection() {
        scroll()
        val repeat = begin("مرّة ثانية!")!!
        assertTrue(context.valid(repeat, false))
        assertEquals("scroll down", repeat.line)
        context.finish(repeat, true)
        assertEquals("scroll down", begin("A little   more.")!!.line)
        context.finish(begin("مرر فوق")!!, true)
        assertEquals("scroll up", begin("again")!!.line)
    }

    @Test fun rejectsAmbiguousOrUnrelatedRequestsAndNeverReplaysOtherActions() {
        for (text in listOf("send again", "مرة ثانية؟", "again and submit", "press enter", "more")) {
            scroll()
            assertNull(begin(text))
            assertNull(begin("again"))
        }
        context.finish(begin("go home")!!, true)
        assertNull(begin("again"))
    }

    @Test fun guideBusyStopAndFailureInvalidateEvenLateSuccess() {
        scroll()
        assertNull(context.begin("again", true, false))
        assertNull(begin("again"))
        scroll()
        val pending = begin("again")!!
        assertFalse(context.valid(pending, true))
        assertNull(context.begin("again", false, true))
        context.finish(pending, true)
        assertNull(begin("again"))
        val interrupted = begin("scroll up")!!
        context.clear()
        context.finish(interrupted, true)
        assertNull(begin("again"))
        scroll()
        context.finish(begin("again")!!, false)
        assertNull(begin("again"))
    }

    @Test fun requiresSameKnownWindowThroughoutAndChecksExpiryAtDispatch() {
        for (other in listOf(null, first.copy(app = "other"), first.copy(id = 2), first.copy(epoch = Any()))) {
            active = first
            scroll()
            active = other
            assertNull(begin("again"))
            active = first
            val step = begin("scroll up")!!
            active = other
            context.finish(step, true)
            active = first
            assertNull(begin("again"))
        }
        scroll()
        val repeat = begin("again")!!
        time = 15_000L
        assertFalse(context.valid(repeat, false))
        scroll()
        time += 15_001L
        assertNull(begin("again"))
    }
}
