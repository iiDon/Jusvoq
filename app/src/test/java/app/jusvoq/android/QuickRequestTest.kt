package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class QuickRequestTest {
    @Test fun bilingualNavigationUsesOnlyExistingCommands() {
        mapOf(
            "مرّر للأسفل!" to "scroll down", "Scroll   UP." to "scroll up",
            "افتح إعدادات البطارية" to "settings battery", "Open Wi-Fi settings" to "settings wifi",
            "افتح إعدادات إمكانية الوصول" to "settings accessibility", "Go home" to "press home",
            "Open About phone" to "settings about", "افتح حول الهاتف" to "settings about",
            "Open About phone settings." to "settings about", "افتح إعدادات حول الهاتف" to "settings about",
            "Open apps settings" to "settings apps", "افتح إعدادات التطبيقات" to "settings apps",
            "Open installed apps settings" to "settings apps",
            "Open language settings" to "settings language", "افتح إعدادات اللغة!" to "settings language",
            "Open system language settings" to "settings language", "افتح إعدادات لغة النظام" to "settings language",
        ).forEach { (request, line) ->
            assertEquals(line, QuickRequest.command(request, false))
            assertTrue(Lines.parse(line).acts)
            assertNull(QuickRequest.command(request, true))
        }
    }

    @Test fun onlyExplicitSystemPagesBypassTheModel() {
        for (request in listOf(
            "Open About me", "Open About", "افتح نبذة عني", "وين حول الهاتف؟",
            "Open About phone?", "لا تفتح إعدادات حول الهاتف",
            "Open app settings", "Open YouTube app settings", "افتح إعدادات تطبيق يوتيوب",
            "Open installed apps settings and uninstall Maps", "افتح إعدادات التطبيقات واحذف تطبيق",
            "Open language settings for Chrome", "افتح إعدادات اللغة في واتساب",
            "Open language settings and switch to Arabic", "افتح إعدادات اللغة، لا أقصد التطبيقات",
            "Open system language settings?", "افتح إعدادات اللغة؟",
        )) {
            assertNull(request, QuickRequest.command(request, guide = false))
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
