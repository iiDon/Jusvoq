package app.jusvoq.android

import app.jusvoq.android.WayScreen.Part
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. Each common switch on a synthetic phone: one press at most, and only Android's own state counts as proof. */
class WaysTest {
    private val settings = "com.android.settings"

    /** [title]: the switch on every page. [real]: Android's own state, null when it does not say. */
    private open inner class Phone(var on: Boolean, val title: String = "Wi\u2011Fi", var real: Boolean? = on) : WayPhone {
        var clock = 0L
        val opened = mutableListOf<String>()
        val pressed = mutableListOf<Part>()
        var backs = 0
        var readyCalls = 0
        var returns = true
        var works = true
        var app = settings
        var extra = emptyList<Part>()
        var words = emptyList<String>()
        var missing = emptySet<String>()
        var texts = ""
        open fun parts(): List<Part> = listOf(Part(1, title, on))
        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override suspend fun ready() { readyCalls++ }
        override suspend fun open(page: WayPage): String? = if (page.action in missing) null else settings.also { opened += page.action }
        override suspend fun look() = WayScreen(app, if (opened.isEmpty()) emptyList() else parts() + extra, words, texts).also { clock += 20 }
        override fun state(way: Way) = real
        override fun light(): Int? = null
        override suspend fun press(part: Part) { pressed += part; if (works) flip() }
        open fun flip() { on = !on; if (real != null) real = on }
        override suspend fun set(part: Part, percent: Int) { error("no slider here") }
        override suspend fun more() = false
        override suspend fun back(times: Int): Boolean { backs += times; return returns }
    }

    private fun turn(phone: Phone, on: Boolean, way: Way = Way.WIFI, app: String = "", sdk: Int = 34) =
        runBlocking { Ways.turn(way, on, app, sdk, phone) }

    private fun fails(phone: Phone, on: Boolean, way: Way = Way.WIFI, app: String = "", sdk: Int = 34): String =
        assertThrows(ActionFailed::class.java) { turn(phone, on, way, app, sdk) }.message!!

    private fun handed(phone: Phone, on: Boolean, way: Way = Way.WIFI, app: String = "", presses: Int = 0): String {
        val why = fails(phone, on, way, app)
        assertTrue(why, why.startsWith(HandedOver.START))
        assertEquals(why, presses, phone.pressed.size)
        assertEquals("$why: the page stays open for the model", 0, phone.backs)
        if (presses == 0) assertTrue(why, "Nothing was" in why) else assertTrue(why, "once" in why && "Nothing was" !in why)
        return why
    }

    // ---- every way ----

    private val titles = mapOf(
        Way.WIFI to listOf("Wi\u2011Fi", "Use Wi\u2011Fi", "\u200fاستخدام Wi-Fi"), Way.BLUETOOTH to listOf("Use Bluetooth", "استخدام البلوتوث"),
        Way.DARK_MODE to listOf("Dark theme", "المظهر الداكن", "Dark mode"), Way.DND to listOf("Do Not Disturb", "وضع \"عدم الإزعاج\""),
        Way.BATTERY_SAVER to listOf("Use Battery Saver", "استخدام ميزة \"توفير شحن البطارية\"", "Power saving", "توفير الطاقة"),
        Way.AIRPLANE to listOf("Airplane mode", "وضع الطيران"), Way.AUTO_ROTATE to listOf("Use auto-rotate", "Auto-rotate screen", "التدوير التلقائي للشاشة"),
        Way.NIGHT_LIGHT to listOf("Use Night Light", "استخدام ميزة \"الإضاءة الليلية\""), Way.LOCATION to listOf("Use location", "استخدام الموقع الجغرافي"),
        Way.NOTIFICATIONS to listOf("All Snapchat notifications", "جميع إشعارات \"Snapchat\""),
        Way.MOBILE_DATA to listOf("Mobile data", "بيانات الجوّال"),
    )

    @Test fun everyWayChangesItsSwitchOnceAndSaysWhatAndroidReports() {
        assertEquals(Way.entries.toSet(), titles.keys)
        for ((way, known) in titles) for (title in known) for (on in listOf(true, false)) for (readable in listOf(true, false)) {
            val app = if (way == Way.NOTIFICATIONS) "Snapchat" else ""
            val phone = Phone(!on, title).apply { if (!readable) real = null }
            val receipt = turn(phone, on, way, app)
            assertEquals("$title $on", Ways.receipt(way.key, app, if (on) "on" else "off"), receipt)
            assertEquals(1, phone.pressed.size)
            assertEquals(way.pages[0].action, phone.opened.single())
            assertEquals(1, phone.backs)
            assertTrue("asked before opening and before the press", phone.readyCalls >= 2)
            for (english in listOf(true, false)) assertNotNull(receipt, LocalReply.done("switch ${way.key} x", receipt, english))
        }
    }

    @Test fun whatIsAlreadySoIsNeverPressed() {
        for (way in Way.entries) {
            val app = if (way == Way.NOTIFICATIONS) "Snapchat" else ""
            val known = Phone(true, titles.getValue(way)[0])
            assertTrue("already" in turn(known, true, way, app))
            assertEquals("no page is needed when Android says it", emptyList<String>(), known.opened)
            val unknown = Phone(true, titles.getValue(way)[0], real = null)
            assertTrue("already" in turn(unknown, true, way, app))
            assertEquals(1, unknown.opened.size)
            assertEquals(0, known.pressed.size + unknown.pressed.size)
        }
    }

    // ---- everything unexpected ----

    @Test fun anUnknownTitleOrTwoOfThemOrAnotherAppIsLeftToTheModel() {
        assertTrue("no control" in handed(Phone(true, "Radio"), false))
        assertTrue("no control" in handed(Phone(true, "Wi-Fi calling"), false))
        assertTrue("Several" in handed(Phone(true).apply { extra = listOf(Part(2, "Use Wi-Fi", true)) }, false))
        assertTrue("Another app" in handed(Phone(true).apply { app = "com.other" }, false))
        assertTrue("Another app" in handed(Phone(true).apply { app = "" }, false))
        val page = Phone(true).apply { missing = Way.WIFI.pages.map { it.action }.toSet() }
        assertTrue("no direct page" in handed(page, false))
        val second = Phone(true).apply { missing = setOf(Way.WIFI.pages[0].action) }
        turn(second, false)
        assertEquals(listOf(Way.WIFI.pages[1].action), second.opened)
    }

    @Test fun aDialogOrADisabledOrSensitiveSwitchIsNotPressed() {
        val covered = object : Phone(true) { override fun parts() = listOf(Part(1, title, on, front = false), Part(5, "OK")) }
        assertTrue("Another window" in handed(covered, false))
        val grey = object : Phone(true) { override fun parts() = listOf(Part(1, title, on, enabled = false)) }
        assertTrue("cannot be used" in handed(grey, false))
        val allow = object : Phone(false, "Allow notifications", real = null) { }.apply { words = listOf("Snapchat") }
        assertTrue("confirmation" in handed(allow, true, Way.NOTIFICATIONS, "Snapchat"))
        val row = object : Phone(false, "Use location") { override fun parts() = listOf(Part(1, title, on, names = listOf(title, "Allow all apps"))) }
        assertTrue("confirmation" in handed(row, true, Way.LOCATION))
    }

    @Test fun theAppOfItsNotificationsMustBeOnThePage() {
        handed(Phone(true, "Show notifications", real = null).apply { words = listOf("Snapchat Web") }, false, Way.NOTIFICATIONS, "Snapchat")
        handed(Phone(true, "All WhatsApp notifications", real = null), false, Way.NOTIFICATIONS, "Snapchat")
        val right = Phone(true, "Show notifications", real = null).apply { words = listOf("Snapchat") }
        assertEquals("notifications for \"Snapchat\" is off", turn(right, false, Way.NOTIFICATIONS, "Snapchat"))
    }

    /** Android builds the row again while the page settles, so the same switch gets another number. */
    @Test fun aRowThatIsBuiltAnewIsStillTheSameSwitch() {
        val phone = object : Phone(true) { override fun parts() = super.parts().map { if (readyCalls >= 2) it.copy(id = it.id + 100) else it } }
        assertEquals("wifi is off", turn(phone, false))
        assertEquals(listOf(101), phone.pressed.map { it.id })
    }

    @Test fun aPageThatChangesBeforeThePressIsNotPressed() {
        for (change in listOf<Phone.() -> Unit>({ app = "com.other" }, { on = !on; real = on }, { extra = listOf(Part(9, "Wi-Fi", true)) })) {
            val phone = object : Phone(true) { override suspend fun ready() { super.ready(); if (readyCalls == 2) change() } }
            assertTrue("changed before" in handed(phone, false))
        }
        val disagree = Phone(true, real = false)
        assertTrue("another state" in handed(disagree, true))
    }

    @Test fun aCorrectionBetweenTheStepsStopsIt() {
        for (at in 1..2) {
            val phone = object : Phone(true) { override suspend fun ready() { super.ready(); if (readyCalls == at) throw ActionFailed("Request changed.") } }
            assertEquals("Request changed.", fails(phone, false))
            assertEquals(0, phone.pressed.size)
            assertEquals(at - 1, phone.opened.size)
        }
    }

    // ---- a press that Android ignores ----

    @Test fun anIgnoredPressIsSaidHonestlyAndNeverRepeated() {
        for (real in listOf(true, null)) {
            val phone = Phone(true, real = real).apply { works = false }
            val why = fails(phone, false)
            assertEquals(Ways.KEPT, why)
            assertEquals(1, phone.pressed.size)
            assertEquals("the page stays open for the user", 0, phone.backs)
            assertTrue(phone.clock < 6_000)
            assertEquals("Android didn't let me change it. The page is open, tap it yourself.", LocalReply.failed("switch wifi off", "switch wifi off: $why", true))
            assertTrue("اضغطه بنفسك" in LocalReply.failed("switch wifi off", "switch wifi off: $why", false)!!)
        }
        // The page shows the change, but Android does not have it.
        val pretends = object : Phone(true) { override fun flip() { on = !on } }
        assertEquals(Ways.KEPT, fails(pretends, false))
    }

    @Test fun aQuestionAfterThePressGoesToTheModel() {
        val asks = object : Phone(true) {
            override fun parts() = listOf(Part(1, title, on, front = pressed.isEmpty())) + if (pressed.isEmpty()) emptyList() else listOf(Part(7, "Turn off"))
        }.apply { works = false }
        assertTrue("may ask" in handed(asks, false, presses = 1))
        val broken = object : Phone(true) { override suspend fun press(part: Part) { super.press(part); throw ActionFailed("the touch was interrupted") } }.apply { works = false }
        assertTrue("without proof" in handed(broken, false, presses = 1))
        val late = object : Phone(true) { override suspend fun press(part: Part) { super.press(part); throw ActionFailed("the touch was interrupted") } }
        assertEquals("the state is the proof", "wifi is off", turn(late, false))
        val refused = object : Phone(true) { override suspend fun press(part: Part) { throw ActionFailed("the user refused or did not answer: x") } }
        assertTrue(fails(refused, false).startsWith("the user refused"))
    }

    @Test fun aPressThatWasNeverSentMayBeDoneByTheModel() {
        class Rebuilt(on: Boolean, real: Boolean?, val meanwhile: Rebuilt.() -> Unit = {}) : Phone(on, real = real) {
            var tries = 0
            override suspend fun press(part: Part) { tries++; meanwhile(); throw NotSent("The button changed. Inspect it again.") }
        }
        for (real in listOf(true, null)) {
            val phone = Rebuilt(true, real)
            val why = handed(phone, false)
            assertTrue(why, "Nothing was pressed" in why && "you may press it" in why)
            assertFalse(why, "do not repeat" in why || "tried its control" in why)
            assertEquals("not tried again here", 1, phone.tries)
            assertTrue("no long wait for a press that never was", phone.clock < 2_000)
        }
        val user = Rebuilt(true, true) { on = false; real = false }
        assertEquals("the user was faster", "wifi is off", turn(user, false))
        val asks = Rebuilt(true, null) { app = "com.android.systemui" }
        handed(asks, false).let { assertTrue(it, "Leave it to the user" in it && "you may press it" !in it) }
        // Any doubt after the press was sent stays a warning.
        val sent = object : Phone(true) { override suspend fun press(part: Part) { super.press(part); throw ActionFailed("The button changed. Inspect it again.") } }.apply { works = false }
        assertTrue("do not repeat the press" in handed(sent, false, presses = 1))
    }

    @Test fun aSwitchThatAndroidHidesIsLeftToTheUser() {
        val hidden = object : Phone(false, "Airplane mode") { override fun parts() = listOf(Part(3, "SIMs"), Part(4, "Data Saver", false)) }.apply { words = listOf("Network & internet") }
        assertEquals(Ways.KEPT, fails(hidden, true, Way.AIRPLANE, sdk = 37))
        assertEquals(0, hidden.pressed.size)
        assertEquals(1, hidden.opened.size)
        val elsewhere = object : Phone(false, "Airplane mode") { override fun parts() = listOf(Part(3, "SIMs")) }
        assertTrue("another page is no proof that it is hidden", fails(elsewhere, true, Way.AIRPLANE, sdk = 37).startsWith(HandedOver.START))
        val older = object : Phone(false, "Airplane mode") { override fun parts() = listOf(Part(3, "SIMs")) }
        assertTrue(fails(older, true, Way.AIRPLANE, sdk = 36).startsWith(HandedOver.START))
    }

    // ---- how long it takes ----

    /** Android 17's way to Bluetooth. A page needs [LOAD] ms, slides for as long again and reports changes meanwhile. */
    private inner class Slow(val time: VirtualTime, val settles: Boolean, val real: Boolean = true) : WayPhone {
        val pages = listOf("Connected devices" to "Connection preferences", "Connection preferences" to "Bluetooth", "Bluetooth" to "Use Bluetooth")
        var on = false
        var at = -1
        var since = 0L
        val pressed = mutableListOf<String>()
        var lied = 0
        private fun go() { since = time.now }
        private fun shown() = if (time.now - since >= LOAD) at else at - 1
        private val changed get() = minOf(time.now, since + 2 * LOAD)
        override fun now() = time.now
        override suspend fun sleep(ms: Long) = kotlinx.coroutines.delay(ms)
        override suspend fun ready() {}
        override suspend fun open(page: WayPage): String { assertTrue(page.passing); at = 0; go(); return settings }
        override suspend fun look(): WayScreen {
            sleep(10)
            val i = shown()
            if (i < 0) return WayScreen("com.user", listOf(Part(9, "x")))
            val row = Part(i, pages[i].second, if (i == 2) on else null)
            return WayScreen(settings, listOf(row), listOf(pages[i].first))
        }
        override fun state(way: Way) = on.takeIf { real }
        override fun light(): Int? = null
        override suspend fun press(part: Part) {
            pressed += part.title
            if (part.on == null) { at++; go() } else { on = true; if (lied > 0) { val until = time.now + 100; time.later(100) { on = false; lied = 0; assertTrue(time.now >= until) } }; since = time.now - LOAD }
            if (settles) ScreenSettle.await({ time.now }, { changed }, time.now - 1, contentReady = false, quiet = 250, max = 1_800)
        }
        override suspend fun set(part: Part, percent: Int) = error("none")
        override suspend fun more() = false
        override suspend fun back(times: Int) = true
    }

    private fun slow(settles: Boolean, real: Boolean = true, lied: Int = 0): Triple<Long, String?, Slow> {
        val time = VirtualTime()
        val phone = Slow(time, settles, real).also { it.lied = lied }
        var said: String? = null
        var end = 0L
        kotlinx.coroutines.CoroutineScope(time).launch {
            said = try { Ways.turn(Way.BLUETOOTH, true, "", 37, phone) } catch (e: ActionFailed) { e.message }
            end = time.now
        }
        time.run()
        return Triple(end, said, phone)
    }

    @Test fun threePressesDoNotWaitForAQuietScreenEach() {
        val (before, _, _) = slow(settles = true)
        val (after, said, phone) = slow(settles = false)
        println("Bluetooth until the proof, simulated: $before -> $after ms")
        assertEquals("bluetooth is on", said)
        assertEquals("each once", listOf("Connection preferences", "Bluetooth", "Use Bluetooth"), phone.pressed)
        assertTrue("$before $after", before - after >= 900)
    }

    @Test fun withoutAndroidsOwnStateTheSwitchMustStayOn() {
        val (_, said, _) = slow(settles = false, real = false)
        assertEquals("bluetooth is on", said)
        val (_, fell, phone) = slow(settles = false, real = false, lied = 1)
        assertEquals("a switch that falls back is no success", Ways.KEPT, fell)
        assertEquals(3, phone.pressed.size)
    }

    // ---- pages without a plain switch ----

    @Test fun twoButtonsThatTakeTurnsWorkLikeASwitch() {
        for ((on, off, name) in listOf(Triple("Turn on now", "Turn off now", "Do Not Disturb"), Triple("التفعيل الآن", "الإيقاف الآن", "وضع \"عدم الإزعاج\""))) {
            val phone = object : Phone(false, real = null) { override fun parts() = listOf(Part(if (this.on) 2 else 1, if (this.on) off else on)) }.apply { words = listOf(name) }
            assertEquals("dnd is on", turn(phone, true, Way.DND))
            assertEquals(on, phone.pressed.single().title)
            phone.pressed.clear()
            assertEquals("dnd is off", turn(phone, false, Way.DND))
            handed(object : Phone(false, real = null) { override fun parts() = listOf(Part(1, on)) }, true, Way.DND) // another page
        }
    }

    @Test fun lightAndDarkSideBySide() {
        for ((dark, light) in listOf("Dark" to "Light", "داكن" to "فاتح")) {
            val phone = object : Phone(false) { override fun parts() = listOf(Part(1, light, !on), Part(2, dark, on)) }
            assertEquals("dark_mode is on", turn(phone, true, Way.DARK_MODE))
            assertEquals(dark, phone.pressed.single().title)
            assertEquals("dark_mode is off", turn(phone, false, Way.DARK_MODE))
            assertEquals(light, phone.pressed.last().title)
        }
    }

    @Test fun aSwitchThatOnlySaysOnOrOffNeedsTheNameOfThePage() {
        val phone = object : Phone(false) { override fun parts() = listOf(Part(1, if (on) "On" else "Off", on)) }.apply { words = listOf("Wi-Fi") }
        assertEquals("wifi is on", turn(phone, true))
        handed(object : Phone(false) { override fun parts() = listOf(Part(1, "Off", on)) }.apply { words = listOf("Advanced") }, true)
        handed(object : Phone(false) { override fun parts() = listOf(Part(1, "Off", on), Part(2, "Off", on)) }.apply { words = listOf("Wi-Fi") }, true)
    }

    @Test fun aSwitchFurtherDownIsFoundByScrolling() {
        var page = 0
        val phone = object : Phone(false, "Dark theme") {
            override fun parts() = if (page < 2) listOf(Part(10 + page, "Row $page")) else super.parts()
            override suspend fun more(): Boolean { page++; return true }
        }
        assertEquals("dark_mode is on", turn(phone, true, Way.DARK_MODE))
        assertEquals(2, page)
    }

    // ---- brightness ----

    private inner class Screen(var level: Int, door: Boolean = false, title: String = "Brightness") : Phone(false, title) {
        var inside = !door
        val sets = mutableListOf<Int>()
        var bright: Int? = level
        override fun light() = bright
        override fun parts() = if (inside) listOf(Part(4, title, level = level, pressable = false)) else listOf(Part(3, "Brightness level"))
        override suspend fun press(part: Part) { pressed += part; inside = true; app = "com.android.systemui" }
        override suspend fun set(part: Part, percent: Int) { sets += percent; if (works) { level = percent; bright = percent } }
    }

    @Test fun brightnessMovesOneKnownSlider() {
        fun ask(wanted: String, screen: Screen) = runBlocking { Ways.brightness(wanted, screen) }
        val plain = Screen(30)
        assertEquals("brightness is 70%", ask("70", plain))
        assertEquals(listOf(70), plain.sets)
        assertEquals("brightness is 90%", ask("up", plain))
        assertEquals("brightness is 100%", ask("up", plain))
        assertEquals("brightness is 100%, as it already was", ask("up", plain))
        assertEquals(3, plain.sets.size)
        assertEquals("never fully dark", "brightness is 5%", ask("down", Screen(12)))
        val behind = Screen(30, door = true, title = "Display brightness")
        assertEquals("brightness is 50%", ask("50", behind))
        assertEquals("the small window and the page", 2, behind.backs)
        val stuck = Screen(30).apply { works = false }
        assertEquals(Ways.KEPT, assertThrows(ActionFailed::class.java) { ask("80", stuck) }.message)
        assertEquals(1, stuck.sets.size)
        val none = Screen(30, title = "Volume")
        assertTrue(assertThrows(HandedOver::class.java) { ask("80", none) }.message!!.contains("no slider"))
        assertEquals("Brightness 50%.", LocalReply.done("switch brightness 50", "brightness is 50%", true))
        assertEquals("السطوع 50%.", LocalReply.done("switch brightness 50", "brightness is 50%", false))
    }

    // ---- words ----

    @Test fun theAnswerIsShortAndWarnsAboutTheInternet() {
        for ((receipt, words) in mapOf(
            "wifi is on" to ("Wi-Fi is on." to "شغلت الواي فاي."),
            "wifi is on, as it already was" to ("Wi-Fi is already on." to "الواي فاي شغال من قبل."),
            "wifi is off" to ("Wi-Fi is off. Chat models need internet to answer." to "طفيت الواي فاي. نماذج الدردشة تحتاج إنترنت عشان ترد."),
            "airplane is on" to ("Airplane mode is on. Chat models need internet to answer." to "شغلت وضع الطيران. نماذج الدردشة تحتاج إنترنت عشان ترد."),
            "airplane is off" to ("Airplane mode is off." to "طفيت وضع الطيران."),
            "mobile_data is off" to ("Mobile data is off. Chat models need internet to answer." to "طفيت بيانات الجوال. نماذج الدردشة تحتاج إنترنت عشان ترد."),
            "location is off. A notice from Android is open" to ("Location is off. There is a notice on the screen." to "طفيت الموقع. وفيه تنبيه مفتوح على الشاشة."),
            "dark_mode is on. Its page is still open" to ("Dark mode is on. Its settings page is still open." to "شغلت الوضع الداكن. وصفحة الإعدادات مفتوحة."),
            "notifications for \"Snapchat\" is off" to ("Snapchat notifications are off." to "طفيت إشعارات Snapchat."),
            "ringer is vibrate" to ("The phone is on vibrate." to "الجوال على الهزاز."),
        )) {
            assertEquals(words.first, Ways.said(receipt, true))
            assertEquals(words.second, Ways.said(receipt, false))
        }
        for (other in listOf("flashlight is on", "media volume is 40%", "media is muted", "wifi is 40%", "x is on")) assertNull(other, Ways.said(other, true))
        assertEquals("Volume 40%.", LocalReply.done("volume 40", "media volume is 40%", true))
    }

    // ---- ringer ----

    private class Ring(override var mode: String, override val allowed: Boolean, val works: Boolean = true) : DeviceActions.Ringer {
        override var fixed = false
        var sets = 0
        override fun set(mode: String): Boolean {
            sets++
            if (mode == "silent" && !allowed) return false
            if (works) this.mode = mode
            return true
        }
    }

    @Test fun theRingerIsReadBackAndTheMissingAccessIsNamed() {
        fun ask(wanted: String, ring: Ring) = runBlocking { DeviceActions.ringer(wanted, ring) }
        assertEquals("ringer is vibrate", ask("vibrate", Ring("ring", allowed = false)))
        assertEquals("ringer is silent", ask("silent", Ring("ring", allowed = true)))
        val same = Ring("silent", allowed = false)
        assertEquals("ringer is silent, as it already was", ask("silent", same))
        assertEquals(0, same.sets)
        assertEquals(DeviceActions.RINGER_ACCESS, assertThrows(ActionFailed::class.java) { ask("silent", Ring("ring", allowed = false)) }.message)
        assertEquals(DeviceActions.RINGER_KEPT, assertThrows(ActionFailed::class.java) { ask("ring", Ring("silent", allowed = true, works = false)) }.message)
        assertTrue("Do Not Disturb access" in LocalReply.failed("switch ringer silent", "switch ringer silent: ${DeviceActions.RINGER_ACCESS}", true)!!)
    }

    private companion object { const val LOAD = 200L }

    // ---- the general press ----

    @Test fun aPressThatChangedNothingSaysSo() {
        assertEquals("pressed \"A\"", PressReceipt.of("pressed \"A\"", 1, 2))
        assertEquals("pressed \"A\"" + PressReceipt.UNCHANGED, PressReceipt.of("pressed \"A\"", 1, 1))
        for ((a, b) in listOf<Pair<Int?, Int?>>(null to null, 1 to null, null to 1)) assertEquals("unknown is not unchanged", "x", PressReceipt.of("x", a, b))
    }
}
