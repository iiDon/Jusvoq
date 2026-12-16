package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class CorrectionPauseTest {
    @Test fun unfinishedReplacementWithdrawsThePreparedTarget() {
        for ((target, suffix) in listOf(
            "Open Battery settings" to ". لا، قصدي…",
            "افتح إعدادات التطبيقات" to "، actually I meant...",
            "Scroll down" to ", no, I mean…",
            "افتح إعدادات الشاشة" to " لا اقصد…",
            "Again" to " — actually I meant…",
        )) {
            val draft = SpeechDraft { 0L }
            draft.partial(target)
            val result = requireNotNull(draft.finish(target + suffix))
            assertFalse(result.reused)
            assertTrue(target, result.request.unfinished)
            assertNull(result.request.command)
            assertFalse(result.request.repeat)
        }
    }

    @Test fun standaloneCueNeedsClarificationButProseAndCompletedCorrectionsDoNot() {
        for (cue in listOf("لا، قصدي…", "Actually I meant…", "أقصد...", "I mean…")) {
            assertTrue(cue, SpeechDraft.Prepared(cue).unfinished)
        }
        for (text in listOf(
            "Open Battery settings, actually I meant Display settings",
            "افتح إعدادات الشاشة لا قصدي الصوت…", "Explain what I mean…",
            "Translate لا، قصدي…", "Open Settings I mean?", "Stop…",
        )) assertFalse(text, SpeechDraft.Prepared(text).unfinished)
    }
}
