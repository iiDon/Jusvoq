package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class CorrectionPauseTest {
    @Test fun commasCanSeparateCorrectionWordsWithoutWhitespace() {
        for (text in listOf("Open Settings,no,I meant…", "افتح الإعدادات،لا،قصدي…",
            "Scroll down،لا,أقصد", "افتح الإعدادات,actually،I mean", "لا،قصدي", "no,I meant")) {
            val request = SpeechDraft.Prepared(text)
            assertTrue(text, request.unfinished)
            assertNull(request.command)
            assertFalse(request.repeat)
        }
        for (text in listOf("noI meant", "لاقصدي", "Open Settings,no,I meant Display",
            "افتح الإعدادات،لا،قصدي الشاشة", "Explain no,I meant", "لا،قصدي؟")) {
            val request = SpeechDraft.Prepared(text)
            assertFalse(text, request.unfinished)
            assertNull(request.command)
        }
    }

    @Test fun trailingCommasAreIgnoredOnlyForIncompleteCorrectionCues() {
        for (text in listOf("Open Battery settings no I meant,", "افتح إعدادات البطارية لا قصدي،",
            "Actually I meant, …", "لا، قصدي،", "Open Settings, لا قصدي،")) {
            val request = SpeechDraft.Prepared(text)
            assertTrue(text, request.unfinished)
            assertNull(request.command)
        }
        for (text in listOf("Open Settings,", "افتح الإعدادات،", "Again,", "Stop،",
            "Open Settings no I meant, Display settings", "لا قصدي؟")) {
            val request = SpeechDraft.Prepared(text)
            assertFalse(text, request.unfinished || request.stop || request.repeat)
            assertNull(request.command)
        }
    }

    @Test fun recognizerCanOmitPunctuationWithoutRevivingTheOldTarget() {
        for (text in listOf(
            "Open Battery settings no I meant", "افتح إعدادات الشاشة لا قصدي", "Scroll down لا أقصد",
            "افتح الإعدادات actually I mean", "Again no I meant", "لا قصدي", "I meant.",
        )) {
            val request = SpeechDraft.Prepared(text)
            assertTrue(text, request.unfinished)
            assertNull(request.command)
            assertFalse(request.repeat)
        }
    }

    @Test fun plainCommandsAndUnrelatedSpeechAreNotPauses() {
        for (text in listOf(
            "Open Battery settings", "افتح إعدادات الشاشة", "Again", "مرة ثانية", "stop",
            "Open Battery settings no I meant Sound", "افتح إعدادات الشاشة لا قصدي الصوت",
            "Tell me what I meant", "اشرح كلمة قصدي", "افتح الإعدادات لا قصدي؟", "Open settings no",
        )) assertFalse(text, SpeechDraft.Prepared(text).unfinished)
    }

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
