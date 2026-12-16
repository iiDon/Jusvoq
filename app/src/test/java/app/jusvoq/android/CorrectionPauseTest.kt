package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class CorrectionPauseTest {
    @Test fun exactSettingsRevisionUsesOnlyTheReplacementInIdleControl() {
        val context = ScrollContext({ 0L }) { null }
        for ((start, suffix, expected) in listOf(
            Triple("Open notifications settings", ", no, I meant إعدادات بلوتوث", "bluetooth"),
            Triple("افتح إعدادات واي فاي", "، لا، قصدي إعدادات إشعارات", "notifications"),
            Triple("Open Display settings", ", no, I meant network settings", "network"),
            Triple("Open Display settings", ", no, I mean network settings", "network"),
            Triple("Open battery settings", " actually I mean sound settings", "sound"),
            Triple("Open sound settings", ", no, I mean open display settings", "display"),
            Triple("Open sound settings", " actually I meant open battery settings", "battery"),
            Triple("افتح إعدادات الشاشة", " لا قصدي افتح إعدادات الشبكة", "network"),
            Triple("افتح إعدادات الشاشة", "، لا، قصدي افتح لي إعدادات الصوت", "sound"),
            Triple("افتح إعدادات الشاشة", " لا قصدي افتحلي إعدادات البطارية", "battery"),
            Triple("افتح إعدادات الشاشة", "، لا، قصدي إعدادات الشبكة", "network"),
            Triple("Open battery settings", ". Actually I meant إعدادات اللغة", "language"),
            Triple("افتح إعدادات التطبيقات", "،لا،قصدي Display settings", "display"),
            Triple("Open Wi-Fi settings", " no I meant sound settings", "sound"),
            Triple("Open Wi Fi settings", ", no, I meant on screen keyboard settings", "keyboard"),
            Triple("افتح إعدادات الشاشة", "، لا، قصدي إعدادات الوايفاي", "wifi"),
        )) {
            val draft = SpeechDraft { 0L }
            draft.partial(start)
            val final = requireNotNull(draft.finish(start + suffix))
            assertFalse(final.reused)
            assertFalse(final.request.unfinished)
            assertEquals("settings $expected", final.request.command)
            assertNull(context.begin(final.request, guide = true, busy = false))
            assertNull(context.begin(final.request, guide = false, busy = true))
            assertEquals("settings $expected", context.begin(final.request, guide = false, busy = false)?.line)
            val paused = SpeechDraft.Prepared(start + suffix + "…")
            assertTrue(paused.unfinished)
            assertNull(paused.command)
        }
    }

    @Test fun neverExtractASettingsPageFromAnAmbiguousOrCompoundCorrection() {
        for (text in listOf(
            "Open Settings no I meant display settings", "Open battery settings no I meant settings",
            "Open battery settings no I meant battery settings", "Open battery settings no I meant display",
            "Open battery settings no I meant display settings?", "Open battery settings no I meant display settings and change it",
            "Open battery settings no I meant display settings no I meant sound settings",
            "Open battery settings no I mean open display settings and change it",
            "Open battery settings actually I mean open display settings?",
            "Open battery settings no I mean open display settings no I mean open sound settings",
            "Open battery settings no I mean open open display settings",
            "افتح إعدادات الشاشة لا قصدي افتح لي إعدادات الشبكة وطف البيانات",
            "افتح إعدادات الشاشة لا قصدي افتحلي إعدادات الشبكة؟",
            "افتح إعدادات الشاشة لا قصدي افتح إعدادات الشبكة لا قصدي افتح إعدادات الصوت",
            "Tell me how to open battery settings no I meant display settings",
            "Scroll down no I meant display settings", "افتح إعدادات الشاشة لا أقصد إعدادات الشبكة",
            "افتح إعدادات الشاشة لا قصدي إعدادات الشبكة؟", "افتح إعدادات الشاشة لا قصدي إعدادات الشبكة وطف البيانات",
        )) assertNull(text, SpeechDraft.Prepared(text).command)
    }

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
            "Open Battery settings" to " no I mean open",
            "Open Battery settings" to ", actually I mean open...",
            "افتح إعدادات الشاشة" to " لا قصدي افتح لي",
            "افتح إعدادات الشاشة" to "، لا، قصدي افتحلي…",
            "افتح إعدادات الشاشة" to " لا قصدي افتح…",
            "افتح إعدادات التطبيقات" to "، actually I meant...",
            "Scroll down" to ", no, I mean…",
            "افتح إعدادات الشاشة" to " لا اقصد…",
            "Again" to " — actually I meant…",
            "Open Display settings" to "… no, I meant…",
            "افتح إعدادات الشاشة" to "… لا، قصدي…",
            "Open Battery settings" to "…no, I meant,",
            "افتح إعدادات البطارية" to "…لا، قصدي،",
            "Open Display settings" to ". No. I meant…",
            "افتح إعدادات الشاشة" to ". لا. قصدي…",
            "Open Battery settings" to "…no...I meant,",
            "افتح إعدادات البطارية" to "، لا…قصدي،",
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
        for (cue in listOf("لا، قصدي…", "Actually I meant…", "أقصد...", "I mean…", "No… I meant…", "لا. قصدي…")) {
            assertTrue(cue, SpeechDraft.Prepared(cue).unfinished)
        }
        for (text in listOf(
            "Open Battery settings, actually I meant Display settings",
            "افتح إعدادات الشاشة لا قصدي الصوت…", "Explain what I mean…",
            "Translate لا، قصدي…", "Open Settings I mean?", "Stop…",
            "Explain…no, I meant…", "اشرح… لا، قصدي…",
            "Explain. No. I meant…", "اشرح. لا. قصدي…", "Open settings noI meant…",
        )) assertFalse(text, SpeechDraft.Prepared(text).unfinished)
    }
}
