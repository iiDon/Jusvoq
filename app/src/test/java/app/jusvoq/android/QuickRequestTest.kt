package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class QuickRequestTest {
    @Test fun bilingualNavigationUsesOnlyExistingCommands() {
        mapOf(
            "مرّر للأسفل!" to "scroll down", "Scroll   UP." to "scroll up",
            "افتح إعدادات البطارية" to "settings battery", "Open Wi-Fi settings" to "settings wifi",
            "افتح إعدادات إمكانية الوصول" to "settings accessibility", "Go home" to "press home",
        ).forEach { (request, line) ->
            assertEquals(line, QuickRequest.command(request, false))
            assertTrue(Lines.parse(line).acts)
            assertNull(QuickRequest.command(request, true))
        }
    }

    @Test fun neverGuessOrRunPartOfARequest() {
        for (request in listOf("وين إعدادات البلوتوث؟", "لا تفتح الإعدادات", "open settings?",
            "Open settings and turn on Bluetooth", "scroll down\npress home", "again", "أرسل", "Go back")) {
            assertNull(request, QuickRequest.command(request, false))
        }
    }

    @Test fun stopIsDistinctFromOtherRequests() {
        assertTrue(QuickRequest.stop("توقّف!"))
        assertTrue(QuickRequest.stop("STOP NOW."))
        assertFalse(QuickRequest.stop("stop music"))
        assertFalse(QuickRequest.stop("وقف المنبه"))
    }
}
