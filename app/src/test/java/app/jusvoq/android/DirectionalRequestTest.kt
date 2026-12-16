package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class DirectionalRequestTest {
    @Test fun isolatedNamesKeepTheOriginalTranscript() {
        val text = "\u200Fافتح إعدادات \u2066Wi-Fi\u2069\u200F!"
        val draft = SpeechDraft { 0L }
        draft.partial(text)
        val final = requireNotNull(draft.finish(text))
        assertTrue(final.reused)
        assertEquals(text, final.request.text)
        assertEquals("settings wifi", final.request.command)
        assertNull(QuickRequest.command(text, guide = true))
        assertEquals("settings bluetooth", QuickRequest.command("Open \u2068Bluetooth\u2069 settings.", false))
    }

    @Test fun pausesAndQuestionsRemainNonExecutable() {
        val text = "افتح إعدادات \u2066Wi-Fi\u2069"
        for (suffix in listOf("…\u200F", "...\u200E")) {
            val request = SpeechDraft.Prepared(text + suffix)
            assertTrue(request.unfinished)
            assertNull(request.command)
        }
        for (suffix in listOf("؟", " and connect", " لا قصدي الصوت")) {
            assertNull(QuickRequest.command(text + suffix, false))
        }
    }

    @Test fun controlsCannotJoinFragmentsOrReverseCommands() {
        assertNull(QuickRequest.command("op\u2066en settings", false))
        assertNull(QuickRequest.command("open \u202Esettings\u202C", false))
    }
}
