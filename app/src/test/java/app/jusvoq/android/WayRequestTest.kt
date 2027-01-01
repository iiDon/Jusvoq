package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. Which whole sentences change a common setting without a model, and what the chat does when the phone cannot finish. */
class WayRequestTest {
    private val apps = AppNames(listOf("WhatsApp" to "com.whatsapp", "Snapchat" to "com.snapchat.android", "Telegram" to "org.telegram.messenger", "Bluetooth" to "app.fake"))
    private fun command(text: String) = QuickRequest.command(text, false, apps)

    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private val good = mapOf(
        "switch wifi on" to listOf("شغل الواي فاي", "شغّل الوايفاي", "فعّل الواي فاي", "لو سمحت شغل الواي فاي", "turn on Wi-Fi", "Turn the wifi on.", "wifi on", "enable Wi‑Fi", "please turn on wi fi"),
        "switch wifi off" to listOf("طف الواي فاي", "طفّي الواي فاي", "أطفئ الواي فاي", "اقفل الواي فاي", "سكر الوايفاي", "طفي الـ wifi", "turn off the wifi", "disable wifi", "switch wifi off"),
        "switch bluetooth on" to listOf("شغل البلوتوث", "turn on bluetooth"), "switch bluetooth off" to listOf("اقفل البلوتوث", "turn Bluetooth off"),
        "switch mobile_data on" to listOf("شغل بيانات الجوال", "شغل البيانات", "فعّل بيانات الهاتف المحمول", "turn on mobile data"), "switch mobile_data off" to listOf("طف بيانات الجوال", "اقفل الداتا", "طف البيانات", "سكر البيانات", "turn off mobile data", "disable cellular data"),
        "switch dark_mode on" to listOf("شغل الوضع الداكن", "فعل الوضع الليلي", "شغل المظهر الداكن", "turn on dark mode", "enable the dark theme", "dark mode on"),
        "switch dark_mode off" to listOf("طفي الوضع الداكن", "الغي الوضع الليلي", "شغل الوضع الفاتح", "turn off dark mode", "turn on light mode"),
        "switch dnd on" to listOf("شغل عدم الإزعاج", "فعّل وضع عدم الإزعاج", "turn on do not disturb"), "switch dnd off" to listOf("طف عدم الازعاج", "Do not disturb off"),
        "switch battery_saver on" to listOf("شغل توفير الطاقة", "شغل وضع توفير الطاقة", "turn on power saving", "شغل توفير البطارية", "turn on battery saver", "turn on power saving mode"), "switch battery_saver off" to listOf("اقفل وضع توفير الطاقة"),
        "switch airplane on" to listOf("شغل وضع الطيران", "شغل نمط الطيران", "turn on airplane mode", "flight mode on"), "switch airplane off" to listOf("اقفل وضع الطيران", "turn airplane mode off"),
        "switch auto_rotate on" to listOf("شغل التدوير التلقائي", "شغل تدوير الشاشة", "شغل تدوير الشاشة تلقائيًا", "turn on auto-rotate", "enable auto rotation"), "switch auto_rotate off" to listOf("وقف تدوير الشاشة", "turn off auto rotate"),
        "switch night_light on" to listOf("شغل الإضاءة الليلية", "turn on night light", "شغل درع لراحة العينَين", "شغل درع راحة العين", "شغّل واقي راحة العين", "فعل وضع راحة العين", "شغل حماية العين", "شغل فلتر الضوء الأزرق",
            "turn on eye comfort shield", "enable the eye comfort mode", "turn on the blue light filter"), "switch night_light off" to listOf("طفي الإضاءة الليلية", "طف درع لراحة العينين", "eye comfort shield off"),
        "switch location on" to listOf("شغل الموقع", "شغل خدمات الموقع", "turn on location", "turn on GPS"), "switch location off" to listOf("طفي الموقع", "اقفل الموقع الجغرافي", "turn off my location"),
        "switch notifications \"com.snapchat.android\" off" to listOf("اقفل اشعارات سناب شات", "طفي إشعارات سناب", "وقف إشعارات تطبيق سناب شات", "turn off notifications for Snapchat", "turn off Snapchat notifications", "disable notifications from the Snapchat app"),
        "switch notifications \"com.whatsapp\" on" to listOf("شغل إشعارات واتساب", "رجع اشعارات الواتساب", "turn on WhatsApp notifications"),
        "switch ringer vibrate" to listOf("حط الجوال هزاز", "خل الجوال على الهزاز", "هزاز", "شغل الهزاز", "put my phone on vibrate", "vibrate mode", "set the ringer to vibrate"),
        "switch ringer silent" to listOf("صامت", "حط الجوال صامت", "خلي الجوال على الوضع الصامت", "شغل الصامت", "الوضع الصامت", "silent mode", "put the phone on silent"),
        "switch ringer ring" to listOf("رجع الصوت", "رجع صوت الجوال", "شيل الصامت", "طفي الهزاز", "شيل الجوال من الصامت", "turn off silent mode", "take my phone off silent"),
        "switch brightness 40" to listOf("حط السطوع على 40%", "خل سطوع الشاشة أربعين بالمية", "set the brightness to 40%", "brightness forty percent"),
        "switch brightness 100" to listOf("ارفع السطوع للآخر", "max brightness"), "switch brightness 50" to listOf("السطوع على النص", "set screen brightness to half"),
        "switch brightness up" to listOf("ارفع السطوع", "زد سطوع الشاشة", "ارفع إضاءة الشاشة شوي", "brightness up", "turn up the brightness", "make the screen brighter"),
        "switch brightness down" to listOf("قصر السطوع", "نزل اضاءة الشاشة", "خفف السطوع", "dim the screen", "turn the brightness down"),
        "settings alarms" to listOf("افتح المنبهات", "open my alarms"), "settings timers" to listOf("افتح المؤقتات", "open timers"),
        "settings data_usage" to listOf("افتح استخدام البيانات", "open data usage"), "settings vpn" to listOf("افتح إعدادات VPN", "open VPN settings"), "settings cast" to listOf("open cast settings", "افتح إعدادات البث"),
        "settings app_info \"com.whatsapp\"" to listOf("افتح معلومات تطبيق واتساب", "open app info for WhatsApp", "open WhatsApp app info"),
        "settings app_language \"com.whatsapp\"" to listOf("افتح لغة تطبيق واتساب", "open app language for WhatsApp"),
        "settings app_notifications \"com.whatsapp\"" to listOf("افتح إعدادات إشعارات واتساب", "open WhatsApp notification settings"),
    )

    @Test fun wholeSentencesInBothLanguages() {
        for ((line, texts) in good) for (text in texts) {
            assertEquals(text, line, command(text))
            Lines.parse(line)
            assertNull("$text in guide mode", QuickRequest.command(text, guide = true, apps))
            assertTrue(text, SpeechDraft.Prepared("${text.trimEnd('.')} لا قصدي").withApps(apps).unfinished)
            assertTrue(text, SpeechDraft.Prepared("${text.trimEnd('.')}…").withApps(apps).unfinished)
        }
    }

    @Test fun anythingElseStaysWithTheModel() {
        for (text in listOf(
            "شغل الواي فاي وافتح واتساب", "طف الواي فاي بعد ساعة", "طف الواي فاي إذا وصلت البيت", "لا تطف الواي فاي", "وش الواي فاي", "الواي فاي", "wifi", "الواي فاي بطيء",
            "شغل الواي فاي؟", "طف الواي فاي لا قصدي البلوتوث", "turn off wifi no I meant bluetooth", "turn off wifi and bluetooth", "turn off wifi at ten", "is wifi on", "why is wifi off",
            "don't turn on wifi", "turn on wifi calling", "turn on the wifi hotspot", "turn off wifi for WhatsApp", "وين الواي فاي", "كيف اشغل الواي فاي", "how do I turn on dark mode",
            "turn on dark mode in WhatsApp", "شغل الوضع الداكن في واتساب", "شغل الوضع", "turn on", "turn off", "طف", "افتح الواي فاي", "open wifi", "افتح الموقع", "سكر الموقع", "open location", "شغل الموقع في سناب",
            "اقفل الاشعارات", "turn off notifications", "اقفل اشعارات نتفلكس", "turn off notifications for Netflix", "اقفل اشعارات واتساب وسناب", "افتح اشعارات واتساب", "اكتم اشعارات واتساب ساعة",
            "turn off notifications for WhatsApp groups", "اقفل اشعارات محمد", "حط المنبه صامت", "خل واتساب صامت", "الفيديو صامت", "صامت لمدة ساعة", "put WhatsApp on silent", "vibrate for ten seconds",
            "ارفع سطوع الصورة", "السطوع", "brightness", "set brightness to 5", "حط السطوع على 5", "السطوع 120%", "ارفع السطوع في الليل", "make the photo brighter", "dim the lights", "نزل الاضاءة",
            "احذف البيانات", "الغ البيانات", "البيانات", "شغل بيانات", "طف موفر البيانات", "شغل تجوال البيانات", "شغل البيانات في الخلفية", "انقل البيانات", "شغل درع", "شغل راحة", "وش درع راحة العين", "راحة العين",
            "شغل حماية البطارية", "شغل حماية العين الساعة 9", "turn on eye comfort shield at night", "turn on eye", "turn on extra brightness", "شغل السطوع التكيفي", "turn on power saving for WhatsApp",
            "شغل وضع السيارة", "شغل الطيران", "turn on airplane", "turn off battery", "افتح معلومات", "افتح معلومات نتفلكس", "open app info", "افتح لغة", "الغ وضع الطيران بكرة", "turn on the bluetooth speaker",
            "شغل البلوتوث في السيارة", "turn off location for Maps", "turn off data saver", "turn off mobile data usage", "turn on data", "طف توفير البيانات", "طف استخدام بيانات الجوال", "طف النت", "ارسل له طف الواي فاي", "قل له شغل البلوتوث",
        )) assertNull(text, command(text)?.takeIf { it.startsWith("switch") || it.startsWith("settings") })
    }

    @Test fun existingRequestsKeepTheirMeaning() {
        for ((text, line) in mapOf("ارفع الصوت" to "press volume_up", "الغ كتم الصوت" to "volume unmute", "افتح الاشعارات" to "press notifications", "open Bluetooth" to "open \"app.fake\"",
            "افتح اعدادات البلوتوث" to "settings bluetooth", "شغل الكشاف" to "torch on", "وقف الموسيقى" to "media pause", "حط الصوت على 40%" to "volume 40",
            "حط مؤقت 5 دقايق" to "timer 300")) assertEquals(text, line, command(text))
    }

    @Test fun completeRequestsNeedOnlyAShortSilence() {
        for (text in listOf("طف الواي فاي", "turn on dark mode", "حط الجوال هزاز", "صامت", "اقفل اشعارات سناب شات", "brightness 40 percent"))
            assertEquals(text, SentenceEnd.COMPLETE, SentenceEnd.after(text, apps))
        for (text in listOf("السطوع على خمسين", "ارفع السطوع", "set the brightness to 40")) assertEquals(text, SentenceEnd.SETTLED, SentenceEnd.after(text, apps))
        for (text in listOf("شغل الوضع", "turn on the", "turn off wifi and", "طف الواي فاي و")) assertNotEquals(text, SentenceEnd.COMPLETE, SentenceEnd.after(text, apps))
    }

    @Test fun theCommandIsStrictAndRefusedInGuideMode() {
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        assertEquals(Command("switch", text = "off", with = "wifi"), Lines.parse("switch wifi OFF"))
        assertEquals(Command("switch", text = "on", with = "notifications", app = "Snap Chat"), Lines.parse("switch notifications \"Snap Chat\" on"))
        assertEquals(Command("switch", text = "40", with = "brightness"), Lines.parse("switch brightness ٤٠٪"))
        for (line in good.keys) {
            assertTrue(line, Lines.parse(line).acts)
            assertNotNull(line, guide.refusal(Lines.parse(line)))
        }
        for (line in listOf("switch", "switch wifi", "switch wifi maybe", "switch nfc on", "switch wifi on off", "switch notifications on", "switch notifications \"\" on", "switch ringer on",
            "switch brightness", "switch brightness 101", "switch brightness on", "settings app_info", "settings app_language x", "settings wifi \"X\"")) assertThrows(line, BadLine::class.java) { Lines.parse(line) }
        for (way in Way.entries) assertEquals(way, Way.of(way.key))
    }

    // ---- the chat around it ----

    private class Rig(override val readOnly: Boolean = false, guide: Boolean = false, val offline: Boolean = false, val script: ArrayDeque<JSONObject> = ArrayDeque()) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val said = mutableListOf<String>()
        val timings = RequestTimes()
        var result: suspend () -> String = { "wifi is off" }
        override val appNames = AppNames(listOf("WhatsApp" to "com.whatsapp"))
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = guide
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, {}, PendingEnd(), { time.now }, times = timings) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun ask(text: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
            time.run()
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the open page"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject =
            actionBatch(listOf(call.args.getJSONArray("lines").getString(0)), { "the open page" }) { ran += "model: ${it.verb} ${it.with}"; result() }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            actionBatch(listOf(attempt.line), screen = null) { beforeDispatch(); ran += attempt.line; result() }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            val part = script.removeFirstOrNull() ?: if (offline) throw ActionFailed("no connection") else JSONObject().put("text", "from the model")
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    @Test fun aFinishedSwitchNeedsNoModelAndIsTimed() {
        val rig = Rig()
        rig.ask("طف الواي فاي")
        assertEquals(listOf("switch wifi off"), rig.ran)
        assertEquals(0, rig.requests.size)
        assertEquals(listOf("Wi-Fi is off. Chat models need internet to answer."), rig.said)
        val times = rig.timings.list.value.single()
        assertEquals(AnswerRoute.PHONE, times.route)
        assertNotNull(times.actionStart)
        assertNotNull(times.actionDone)
    }

    @Test fun anUnfinishedOneGoesToTheModelWithATrueNote() {
        val rig = Rig()
        rig.result = { throw HandedOver("Opened the page for Wi-Fi. Several controls have that name. Nothing was pressed.") }
        rig.ask("turn off wifi")
        assertEquals("the phone tried once", 1, rig.ran.size)
        val sent = rig.requests.single()
        assertTrue(sent, "turn off wifi" in sent && "Nothing was pressed" in sent && "from the app, not the user" in sent)
        assertEquals(listOf("from the model"), rig.said)
    }

    @Test fun whatOnlyAFingerCanDoIsNotGivenToTheModel() {
        val rig = Rig()
        rig.result = { throw ActionFailed(Ways.KEPT) }
        rig.ask("turn on airplane mode")
        assertEquals(1, rig.ran.size)
        assertEquals(0, rig.requests.size)
        assertEquals(listOf("Android didn't let me change it. The page is open, tap it yourself."), rig.said)
        rig.result = { throw ActionFailed(PhoneControl.LOCKED) }
        rig.ask("turn on airplane mode")
        assertEquals("Unlock the phone first.", rig.said.last())
    }

    @Test fun aCorrectionWhileThePageOpensStopsThePress() {
        val rig = Rig()
        var pressed = false
        rig.result = {
            delay(500)
            currentCoroutineContext()[ChatInputGuard]!!.awaitCurrent()
            pressed = true
            "wifi is off"
        }
        rig.chat.ask(checkNotNull(SpeechDraft { rig.time.now }.finish("turn off wifi")).also { it.firstDispatch { _, _ -> } })
        rig.time.run(until = 200)
        rig.result = { "bluetooth is off" }
        rig.ask("no, turn off bluetooth instead of that")
        assertFalse(pressed)
        assertEquals("the new words go to the model", 1, rig.requests.size)
    }

    @Test fun guideAndPrivateSessionsAskTheModel() {
        for (rig in listOf(Rig(guide = true), Rig(readOnly = true))) {
            for (text in listOf("طف الواي فاي", "حط الجوال هزاز", "turn on dark mode")) rig.ask(text)
            assertEquals(emptyList<String>(), rig.ran)
            assertEquals(3, rig.requests.size)
        }
    }

    @Test fun whenTheModelCutsItsOwnConnectionThePhoneAnswers() {
        fun call() = JSONObject().put("functionCall", JSONObject().put("name", "act").put("id", "a").put("args", JSONObject().put("lines", JSONArray(listOf("switch wifi off")))))
        val rig = Rig(offline = true, script = ArrayDeque(listOf(call())))
        rig.ask("قفل الواي فاي بعدين علمني")
        assertEquals(listOf("model: switch wifi"), rig.ran)
        assertEquals(listOf("Wi-Fi is off. Chat models need internet to answer."), rig.said)
    }

    @Test fun oneSwitchCanEndAModelTurn() {
        val kept = JSONObject().put("ok", false).put("error", "switch airplane on: ${Ways.KEPT}")
        assertFalse("Android's no is an answer, not a step to think harder about", StepResult.missed(kept))
        val result = JSONObject().put("ok", true).put("done", JSONArray(listOf("dark_mode is on"))).put("screen", "app: x")
        assertEquals("Dark mode is on.", StepResult.closing("switch dark_mode on", result, "app: x", true, "[silent]"))
        assertNull(StepResult.closing("switch dark_mode on", JSONObject().put("ok", false), "app: x", true, "[silent]"))
    }
}
