package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class QuickRequestTest {
    @Test fun batterySaverCorrectionsOnlyNavigateToTheFinalExplicitPage() {
        val draft = SpeechDraft { 0L }
        draft.partial("Open battery settings")
        val final = requireNotNull(draft.finish("Open battery settings, no I meant battery saver settings"))
        assertFalse(final.reused)
        assertEquals("settings battery_saver", final.request.command)
        assertEquals("settings battery", QuickRequest.command("افتح إعدادات توفير الطاقة، لا قصدي إعدادات البطارية", false))
        assertTrue(SpeechDraft.Prepared("افتح إعدادات توفير البطارية لا قصدي").unfinished)
        assertNull(QuickRequest.command("Open battery settings, no I meant turn on battery saver", false))
    }

    @Test fun networkOverviewAndWifiRemainDistinctAfterCorrections() {
        val draft = SpeechDraft { 0L }
        draft.partial("Open network settings")
        val final = requireNotNull(draft.finish("افتح إعدادات الواي فاي"))
        assertFalse(final.reused)
        assertEquals("settings wifi", final.request.command)
        assertEquals("settings network", QuickRequest.command("افتح إعدادات الشبكة", false))
        assertNull(QuickRequest.command("Open network settings for Wi-Fi", false))
    }

    @Test fun systemShortcutsOnlyOpenExplicitPages() {
        for ((page, labels) in mapOf(
            "network" to listOf("Network settings", "Network & internet settings", "Network and internet settings",
                "إعدادات الشبكة", "إعدادات الشبكة والإنترنت"),
            "keyboard" to listOf("On-screen keyboard settings", "Onscreen keyboard settings",
                "On screen keyboard settings", "On‑screen keyboard settings",
                "إعدادات لوحة المفاتيح على الشاشة", "إعدادات لوحة المفاتيح الظاهرية"),
            "wifi" to listOf("Wi Fi settings", "إعدادات Wi Fi", "إعدادات الوايفاي",
                "إعدادات وايفاي", "إعدادات واي فاي"),
            "notifications" to listOf("Notifications settings", "إعدادات إشعارات"),
            "bluetooth" to listOf("إعدادات بلوتوث"),
            "battery_saver" to listOf("Battery saver settings", "إعدادات توفير الطاقة", "إعدادات توفير البطارية"),
            "location" to listOf("Location settings", "إعدادات الموقع", "إعدادات الموقع الجغرافي"),
            "default_apps" to listOf("Default apps settings", "Default app settings", "إعدادات التطبيقات الافتراضية"),
            "storage" to listOf("Storage settings", "Phone storage settings", "إعدادات التخزين", "إعدادات مساحة التخزين"),
            "date_time" to listOf("Date and time settings", "Date & time settings", "إعدادات التاريخ والوقت", "إعدادات الوقت والتاريخ"),
        )) {
            for (label in labels) for (prefix in listOf("Open ", "افتح لي ")) {
                val text = prefix + label
                assertEquals(text, "settings $page", QuickRequest.command(text, false))
                assertNull(QuickRequest.command(text, true))
                assertTrue(SpeechDraft.Prepared("$text…").unfinished)
                assertEquals(page, Lines.parse("settings $page").text)
            }
        }
        for (text in listOf(
            "Open network settings and turn off mobile data", "افتح إعدادات الشبكة وغيّر الشريحة",
            "Open battery saver", "افتح توفير الطاقة", "Turn on battery saver", "طف توفير البطارية",
            "Open battery saver settings and enable it", "افتح إعدادات توفير الطاقة وشغله",
            "Open battery saver settings?", "لا تفتح إعدادات توفير البطارية",
            "Open network settings?", "افتح إعدادات الشبكة، لا، قصدي…",
            "Open notifications settings for Maps", "Open notifications settings?",
            "افتح إعدادات إشعارات واتساب", "افتح إعدادات بلوتوث وشبك السماعة",
            "افتح إعدادات واي فاي؟", "افتح إعدادات وايفاي وطفه",
            "Open keyboard", "Change the default keyboard", "افتح لوحة المفاتيح",
            "Open keyboard settings", "Open on screen keyboard settings for Gboard",
            "Open Wi Fi settings?", "افتح إعدادات الوايفاي وغيّر الشبكة",
            "Open on-screen keyboard settings for Gboard", "افتح إعدادات لوحة المفاتيح على الشاشة؟",
            "Open storage", "افتح الساعة", "Open storage settings for Maps", "افتح إعدادات التخزين واحذف الملفات",
            "Open date and time settings and change the time zone", "افتح إعدادات التاريخ والوقت؟",
            "افتح إعدادات التخزين لا قصدي البطارية", "Open Date & time settings?",
            "Open location", "افتح الموقع", "Open location settings for Maps", "افتح إعدادات الموقع وشغله",
            "Open default apps settings and change my browser", "افتح إعدادات التطبيقات الافتراضية؟",
        )) assertNull(text, QuickRequest.command(text, false))

        val draft = SpeechDraft { 0L }
        draft.partial("Open storage settings")
        val corrected = requireNotNull(draft.finish("افتح إعدادات التاريخ والوقت"))
        assertFalse(corrected.reused)
        assertEquals("settings date_time", corrected.request.command)
    }

    @Test fun hesitationCannotCommitAPreparedShortcutOrRepeat() {
        for (text in listOf("Open Bluetooth settings", "افتح إعدادات البلوتوث", "Scroll down", "مرر لتحت")) {
            for (suffix in listOf("...", "…", " ... ", "..")) {
                val draft = SpeechDraft { 0L }
                draft.partial(text)
                val final = requireNotNull(draft.finish(text + suffix))
                assertFalse(final.reused)
                assertNull(final.request.command)
                assertTrue(final.request.unfinished)
            }
            assertNotNull(QuickRequest.command("$text.", false))
            assertNotNull(QuickRequest.command("$text!", false))
        }
        assertFalse(QuickRequest.followUp("again..."))
        assertFalse(QuickRequest.followUp("مرة ثانية…"))
        assertTrue(QuickRequest.stop("Stop..."))
        assertTrue(QuickRequest.stop("توقف…"))
        assertTrue(SpeechDraft.Prepared("again...").unfinished)
        assertFalse(SpeechDraft.Prepared("Explain this paragraph…").unfinished)
        assertFalse(SpeechDraft.Prepared("توقف…").unfinished)
    }

    @Test fun mixedSystemLabelsAndPoliteRequestsRemainExact() {
        mapOf(
            "افتح لي إعدادات Wi-Fi" to "settings wifi",
            "افتح إعدادات WiFi" to "settings wifi",
            "افتح Bluetooth settings" to "settings bluetooth",
            "افتح إعدادات Bluetooth" to "settings bluetooth",
            "Open إعدادات الشاشة" to "settings display",
            "افتح About phone" to "settings about",
            "افتحلي الإعدادات" to "settings home",
            "Please open Display settings." to "settings display",
            "Open Wi‑Fi settings please!" to "settings wifi",
            "لو سمحت افتح لي إعدادات اللغة" to "settings language",
        ).forEach { (text, command) ->
            assertEquals(text, command, QuickRequest.command(text, false))
            assertNull(text, QuickRequest.command(text, true))
            assertTrue(Lines.parse(command).acts)
        }
        listOf(
            "افتح Wi-Fi", "افتح Bluetooth", "افتح About me", "افتح لي إعدادات Wi-Fi؟",
            "افتح إعدادات Bluetooth وشغله", "لا تفتح Display settings",
            "Please open settings for Maps", "Open إعدادات الشاشة and change brightness",
            "افتح لي إعدادات WiFi لا أقصد Bluetooth", "Please go home", "Please open settings?",
        ).forEach { assertNull(it, QuickRequest.command(it, false)) }
    }

    @Test fun finalMixedLabelReplacesAnEarlierPreparedPage() {
        val draft = SpeechDraft { 0L }
        draft.partial("افتح إعدادات Bluetooth")
        val final = requireNotNull(draft.finish("افتح إعدادات Wi-Fi"))
        assertFalse(final.reused)
        assertEquals("settings wifi", final.request.command)
    }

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
            "Open settings and turn on Bluetooth", "scroll down\npress home", "again", "أرسل", "Go back?")) {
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
