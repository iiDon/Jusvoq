package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Issue #75. Which complete sentences run without a model, and which never do. */
class InstantCommandsTest {
    private val installed = listOf(
        "WhatsApp" to "com.whatsapp", "YouTube" to "com.google.android.youtube", "Instagram" to "com.instagram.android",
        "Snapchat" to "com.snapchat.android", "TikTok" to "com.zhiliaoapp.musically", "X" to "com.twitter.android",
        "Telegram" to "org.telegram.messenger", "Maps" to "com.google.android.apps.maps", "Chrome" to "com.android.chrome",
        "Camera" to "com.sec.android.app.camera", "المصحف" to "app.quran", "Yahoo!" to "app.yahoo",
        "Notes" to "app.notes.one", "\u200fNotes" to "app.notes.two", "Notes Pro" to "app.notes.pro",
        "Phone" to "com.android.contacts", "Contacts" to "com.android.contacts", "Settings" to "app.fake.settings",
        "Bluetooth settings" to "app.fake.bluetooth", "الكشاف" to "app.fake.torch",
    )
    private val apps = AppNames(installed)
    private fun command(text: String, apps: AppNames = this.apps) = QuickRequest.command(text, false, apps)
    private fun open(name: String) = "open \"$name\""

    // ---- the command language ----

    @Test fun newCommandsParseStrictly() {
        for ((line, expected) in mapOf(
            "torch on" to Command("torch", text = "on"), "torch OFF" to Command("torch", text = "off"),
            "volume 40" to Command("volume", text = "40"), "volume ٤٠٪" to Command("volume", text = "40"),
            "volume 0%" to Command("volume", text = "0"), "volume mute" to Command("volume", text = "mute"),
            "volume unmute" to Command("volume", text = "unmute"), "media play" to Command("media", text = "play"),
            "media pause" to Command("media", text = "pause"), "media next" to Command("media", text = "next"),
            "media previous" to Command("media", text = "previous"), "press volume_up" to Command("press", text = "volume_up"),
        )) {
            assertEquals(line, expected, Lines.parse(line))
            assertTrue(line, Lines.parse(line).acts)
        }
        for (line in listOf("torch", "torch maybe", "torch on off", "volume", "volume 101", "volume -5", "volume loud",
            "volume 40 50", "volume mute 40", "media", "media stop", "media next next")) {
            assertThrows(line, BadLine::class.java) { Lines.parse(line) }
        }
    }

    @Test fun guideModeRefusesEveryInstantCommand() {
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        for (line in listOf("torch on", "torch off", "volume 40", "volume mute", "volume unmute", "media play", "media next", "press recents")) {
            assertNotNull(line, guide.refusal(Lines.parse(line)))
            assertNull(line, guide.copy(guide = false).refusal(Lines.parse(line)))
        }
        for (text in listOf("شغل الكشاف", "افتح واتساب", "pause the music")) {
            assertNotNull(text, command(text))
            assertNull(text, QuickRequest.command(text, guide = true, apps))
            assertNull(text, ScrollContext({ 0L }) { null }.begin(SpeechDraft.Prepared(text).withApps(apps), guide = true, busy = false))
        }
    }

    // ---- device requests ----

    @Test fun naturalDevicePhrasesRunLocally() {
        for ((line, texts) in mapOf(
            "torch on" to listOf("شغّل الكشاف", "شغل الكشاف.", "افتح الكشاف", "ولع الكشاف", "لو سمحت شغل الكشاف", "Turn on the flashlight", "Torch on!"),
            "torch off" to listOf("طف الكشاف", "طفّي الكشاف", "أطفئ الكشاف", "سكر الكشاف", "Turn the flashlight off", "please turn off the torch"),
            "press volume_up" to listOf("ارفع الصوت", "علّي الصوت", "زد الصوت", "Volume up", "turn up the volume"),
            "press volume_down" to listOf("قصّر الصوت", "نزل الصوت", "وطي الصوت", "Turn the volume down"),
            "volume mute" to listOf("اكتم الصوت", "mute the sound"),
            "volume unmute" to listOf("الغِ كتم الصوت", "unmute the volume"),
            "media pause" to listOf("وقف الأغنية", "وقف الاغنيه", "أوقف الموسيقى", "وقف الموسيقي", "Pause the music", "stop the music"),
            "media play" to listOf("شغل الموسيقى", "كمل الأغنية", "resume the music"),
            "media next" to listOf("الأغنية التالية", "الأغنية اللي بعدها", "next song", "skip this song"),
            "media previous" to listOf("الأغنية السابقة", "previous track"),
            "press notifications" to listOf("افتح الإشعارات", "ورني الإشعارات", "Open notifications", "show my notifications"),
            "press recents" to listOf("افتح التطبيقات الأخيرة", "Show recent apps"),
        )) for (text in texts) {
            assertEquals(text, line, command(text))
            assertEquals("$text without an app list", line, command(text, AppNames.NONE))
            assertFalse(text, QuickRequest.stop(text))
            assertTrue(text, SpeechDraft.Prepared("${text.trimEnd('.', '!')}…").unfinished)
            assertTrue(text, SpeechDraft.Prepared("${text.trimEnd('.', '!')} لا قصدي").unfinished)
            Lines.parse(line)
        }
    }

    @Test fun shortUnclearOrLongerDeviceRequestsStayWithTheModel() {
        for (text in listOf("التالي", "next", "السابق", "previous", "mute", "اكتم", "pause", "play", "شغل", "طف", "الصوت", "الكشاف", "recents",
            "شغل الفلاش", "شغل الكشاف؟", "لا تشغل الكشاف", "don't turn on the flashlight", "شغل الكشاف وارفع الصوت",
            "شغل الكشاف بعد دقيقة", "turn on the flashlight in ten minutes", "ارفع الصوت شوي في الفيديو", "ارفع صوت المنبه",
            "وقف الصوت", "وقف المؤقت", "وقف الفيديو", "stop music at ten", "شغل اغنية لعبدالمجيد", "play music by Fairuz",
            "شغل الكشاف لا قصدي طف الكشاف", "turn on the flashlight no I meant volume up",
            "open notifications from Maps", "افتح الاشعارات وامسحها", "شغل الكشاف\nطف الكشاف")) assertNull(text, command(text))
        for (text in listOf("وقف", "وقّف!", "stop", "توقف")) {
            assertTrue(text, QuickRequest.stop(text))
            assertNull(text, command(text))
        }
    }

    // ---- apps ----

    @Test fun oneExactAppNameOpensThatPackage() {
        for ((text, target) in mapOf(
            "افتح واتساب" to "com.whatsapp", "افتح لي واتساب" to "com.whatsapp", "افتحلي الواتساب." to "com.whatsapp",
            "شغّل تطبيق واتساب" to "com.whatsapp", "افتح تطبيق واتساب" to "com.whatsapp", "لو سمحت افتح WhatsApp" to "com.whatsapp",
            "Open WhatsApp" to "com.whatsapp", "please open whatsapp" to "com.whatsapp", "Open WhatsApp app" to "com.whatsapp",
            "open the Camera app" to "com.sec.android.app.camera", "افتح الكاميرا" to "com.sec.android.app.camera",
            "افتح يوتيوب" to "com.google.android.youtube", "افتح انستا" to "com.instagram.android",
            "افتح إنستقرام" to "com.instagram.android", "افتح سناب" to "com.snapchat.android", "افتح سناب شات" to "com.snapchat.android",
            "افتح تيك توك" to "com.zhiliaoapp.musically", "افتح تويتر" to "com.twitter.android", "افتح إكس" to "com.twitter.android",
            "open Twitter" to "com.twitter.android", "افتح قوقل ماب" to "com.google.android.apps.maps",
            "افتح الخرائط" to "com.google.android.apps.maps", "افتح كروم" to "com.android.chrome",
            "افتح تيليجرام" to "org.telegram.messenger", "افتح المصحف" to "app.quran", "Open Yahoo!" to "app.yahoo",
            "open notes pro" to "app.notes.pro",
        )) {
            assertEquals(text, open(target), command(text))
            assertEquals(text, target, Lines.parse(command(text)!!).text)
            assertNull("$text without an app list", command(text, AppNames.NONE))
        }
    }

    @Test fun anythingMoreOrLessThanOneNameGoesToTheModel() {
        for (text in listOf(
            "افتح واتساب وارسل لمحمد", "افتح واتساب وأرسل", "open WhatsApp and send hi", "open WhatsApp for me", "افتح واتساب؟", "open whatsapp?",
            "لا تفتح واتساب", "don't open WhatsApp", "افتح واتسا", "open whats", "open what", "افتح", "open", "افتح تطبيق", "شغل تطبيق",
            "افتح محادثة واتساب", "واتساب", "whatsapp", "شغل يوتيوب", "شغل واتساب", "افتح يوتيوب واتساب", "افتح واتساب، ويوتيوب",
            "open netflix", "افتح نتفلكس", "افتح جيميل", "how do I open WhatsApp", "وين واتساب", "open WhatsApp\nopen Chrome",
        )) assertNull(text, command(text))
    }

    @Test fun sharedLabelsAndSharedPackagesAreNeverGuessed() {
        assertNull(command("open notes"))
        assertNull("one package with two icons", command("open contacts"))
        assertNull(command("open phone"))
        // An alias never hides a real label, and never chooses between two installed packages.
        assertEquals(open("app.other"), command("افتح واتساب", AppNames(installed + ("واتساب" to "app.other"))))
        assertNull(command("افتح واتساب", AppNames(installed + ("واتساب" to "app.other") + ("واتساب" to "com.whatsapp"))))
        assertNull(command("افتح الكاميرا", AppNames(listOf("A" to "com.android.camera2", "B" to "com.google.android.GoogleCamera"))))
        assertEquals("the same icon listed twice is one app", open("app.x"), command("open x", AppNames(listOf("X" to "app.x", "X" to "app.x"))))
    }

    @Test fun settingsPagesAndDevicePhrasesKeepPriorityOverAppLabels() {
        assertEquals("settings home", command("open settings"))
        assertEquals("settings bluetooth", command("Open Bluetooth settings"))
        assertEquals("settings battery", command("Open display settings, no I meant battery settings"))
        assertEquals("torch on", command("افتح الكشاف"))
        assertNull(command("Open display settings no I meant WhatsApp"))
    }

    @Test fun correctionsNeverOpenTheFirstApp() {
        for (text in listOf("افتح واتساب لا قصدي تيليجرام", "افتح واتساب، لا، قصدي افتح تيليجرام", "افتح واتساب لا افتح تيليجرام",
            "Open WhatsApp, no, I meant Telegram", "open WhatsApp actually I mean open Telegram", "open WhatsApp no Telegram")) {
            val request = SpeechDraft.Prepared(text).withApps(apps)
            assertNull(text, request.command)
            assertFalse(text, request.unfinished)
        }
        for (text in listOf("افتح واتساب لا قصدي", "افتح واتساب، لا، قصدي…", "افتح واتساب لا قصدي افتح", "افتح واتساب…", "افتح واتساب...",
            "Open WhatsApp, no, I meant", "open WhatsApp actually I mean open", "open WhatsApp..")) {
            val request = SpeechDraft.Prepared(text).withApps(apps)
            assertNull(text, request.command)
            assertTrue(text, request.unfinished)
        }
        val draft = SpeechDraft { 0L }
        draft.partial("افتح واتساب")
        val final = requireNotNull(draft.finish("افتح تيليجرام"))
        assertEquals(open("org.telegram.messenger"), final.request.withApps(apps).command)
    }

    @Test fun installedAppsNeverChangeWhatWasAlreadyRecognized() {
        for (text in listOf("وقف", "again", "open settings", "scroll down", "open settings…")) {
            val request = SpeechDraft.Prepared(text)
            assertSame(text, request, request.withApps(apps))
        }
        for (name in AppNames.ALIASES.keys) assertEquals(name, QuickRequest.normalized(name))
        for (packages in AppNames.ALIASES.values) for (name in packages) assertTrue(name, Regex("[A-Za-z0-9_.]+").matches(name))
    }
}
