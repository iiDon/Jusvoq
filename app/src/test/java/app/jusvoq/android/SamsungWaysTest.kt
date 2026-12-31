package app.jusvoq.android

import app.jusvoq.android.WayScreen.Part
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/**
 * Issue #75. Pages in the shape of Samsung's One UI, with the titles of its manuals and support pages (docs/samsung-settings.md).
 * Which page a Settings action opens there is not known from those, so both possible ones are tried. No Samsung phone was used.
 */
class SamsungWaysTest {
    /** [title]: the page. [bar]: the switch at its top, which has the name of the page or only says on or off. */
    private class Page(val title: String, val rows: List<Row>)
    /** [on]: null for a row that only opens a page. [split]: the row opens a page and the switch in it is separate. */
    private data class Row(val title: String, val on: Boolean? = null, val split: Boolean = false, val to: String? = null, val level: Int? = null)

    private class Phone(val start: String, val pages: MutableMap<String, Page>, val reads: Boolean = true, override val asked: Boolean = false) : WayPhone {
        var off = 0
        override suspend fun pressOff(part: Part) { off++; press(part) }
        var clock = 0L
        var at = ""
        val changed = mutableListOf<String>()
        val doors = mutableListOf<String>()
        val opened = mutableListOf<WayPage>()
        var target = ""
        private fun id(i: Int, switch: Boolean) = at.hashCode() + i * 2 + if (switch) 1 else 0
        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override suspend fun ready() {}
        override suspend fun open(page: WayPage): String { opened += page; at = start; return SETTINGS }
        override suspend fun look(): WayScreen {
            clock += 10
            val page = pages.getValue(at)
            return WayScreen(SETTINGS, page.rows.flatMapIndexed { i, r ->
                listOfNotNull(Part(id(i, false), r.title, pressable = r.level == null, level = r.level).takeIf { r.on == null || r.split }, r.on?.let { Part(id(i, true), r.title, it) })
            }, listOf(page.title), page = page.title)
        }
        override fun state(way: Way) = if (!reads || target.isEmpty()) null else pages.values.flatMap { it.rows }.find { it.title == target }?.on
        override fun light(): Int? = null
        override suspend fun press(part: Part) {
            val page = pages.getValue(at)
            val row = page.rows.first { it.title == part.title }
            if (part.on == null) { doors += row.title; at = checkNotNull(row.to) { "pressed the row ${row.title}" }; return }
            changed += "$at: ${row.title}"
            // A bar that only says its state gets another text. Everything about the same setting changes with it.
            pages[at] = Page(page.title, page.rows.map { if (it == row) it.copy(on = !it.on!!, title = turned[it.title] ?: it.title) else it })
        }
        override suspend fun set(part: Part, percent: Int) {
            changed += part.title
            val page = pages.getValue(at)
            pages[at] = Page(page.title, page.rows.map { if (it.title == part.title) it.copy(level = percent) else it })
        }
        override suspend fun more() = false
        override suspend fun back(times: Int) = true
    }

    private fun turn(phone: Phone, way: Way, on: Boolean, app: String = "") = runBlocking { Ways.turn(way, on, app, 36, phone) }
    private fun left(phone: Phone, way: Way, on: Boolean): String = assertThrows(HandedOver::class.java) { turn(phone, way, on) }.message!!

    private fun connections(ar: Boolean, flight: String) = Page(if (ar) "الاتصالات" else "Connections", listOf(
        Row("Wi-Fi · HOME_5G", true, split = true), Row(if (ar) "البلوتوث" else "Bluetooth", false, split = true),
        Row(if (ar) "NFC وعمليات الدفع بدون اتصال" else "NFC and contactless payments", false, split = true), Row(flight, false, split = true),
        Row(if (ar) "استخدام البيانات" else "Data usage"), Row(if (ar) "إدارة بطاقة SIM" else "SIM manager"),
        Row(if (ar) "نقطة اتصال الهواتف المحمولة والتقييد" else "Mobile Hotspot and Tethering"), Row(if (ar) "المزيد من ضبط الاتصال" else "More connection settings")))

    @Test fun oneRowOfSeveralSwitchesIsTheRightOne() {
        for ((ar, flight) in listOf(false to "Flight mode", false to "Airplane mode", true to "وضع الطيران")) for (reads in listOf(true, false)) {
            for ((way, title) in listOf(Way.WIFI to "Wi-Fi · HOME_5G", Way.BLUETOOTH to if (ar) "البلوتوث" else "Bluetooth", Way.AIRPLANE to flight)) {
                val phone = Phone("c", mutableMapOf("c" to connections(ar, flight)), reads).apply { target = title }
                val on = way != Way.WIFI
                assertEquals("${way.key} is ${if (on) "on" else "off"}", turn(phone, way, on))
                assertEquals("only its own switch, once", listOf("c: $title"), phone.changed)
                assertEquals(emptyList<String>(), phone.doors)
            }
            // The page has none of these, and nothing else is pressed instead.
            for (way in listOf(Way.MOBILE_DATA, Way.LOCATION, Way.BATTERY_SAVER, Way.DND)) {
                val phone = Phone("c", mutableMapOf("c" to connections(ar, flight)))
                left(phone, way, true)
                assertEquals(emptyList<String>(), phone.changed + phone.doors)
            }
        }
    }

    /** Each setting's own page: the switch at the top is called like the page, or only says its state. */
    /** The row can be readable a moment before its own switch. Pressing the row would only open another page. */
    @Test fun aSwitchThatAppearsAfterItsRowIsUsedInstead() {
        val late = Page("Connections", listOf(Row("Wi-Fi", true, split = true), Row("Flight mode", to = "air")))
        val real = Phone("late", mutableMapOf("late" to late, "c" to connections(false, "Flight mode")))
        var looks = 0
        val slow = object : WayPhone by real { override suspend fun look(): WayScreen { if (++looks == 4) real.at = "c"; return real.look() } }
        assertEquals("airplane is on", runBlocking { Ways.turn(Way.AIRPLANE, true, "", 36, slow) })
        assertEquals("only its own switch, once", listOf("c: Flight mode"), real.changed)
        assertEquals("no row was pressed", emptyList<String>(), real.doors)
    }

    @Test fun theSwitchAtTheTopOfItsOwnPage() {
        for ((way, names) in mapOf(Way.BLUETOOTH to listOf("Bluetooth", "البلوتوث"), Way.WIFI to listOf("Wi-Fi"), Way.AIRPLANE to listOf("Flight mode", "وضع الطيران"),
            Way.DND to listOf("Do not disturb", "عدم الإزعاج"), Way.BATTERY_SAVER to listOf("Power saving", "توفير الطاقة"),
            Way.NIGHT_LIGHT to listOf("Eye comfort shield", "درع لراحة العينَين"), Way.LOCATION to listOf("Location", "الموقع"))) for (name in names) {
            for (bar in listOf(name, "Off", "غير مفعل", "إيقاف التشغيل")) {
                val more = listOf(Row("إيقاف تشغيل Always On Display", true), Row("Turn off 5G", true), Row("Location services"), Row("Adaptive brightness", true))
                val phone = Phone("p", mutableMapOf("p" to Page(name, listOf(Row(bar, false)) + more)), reads = false)
                assertEquals("$name $bar", "${way.key} is on", turn(phone, way, true))
                assertEquals(listOf("p: $bar"), phone.changed)
            }
        }
    }

    @Test fun oneMorePageOnTheWay() {
        fun check(way: Way, parent: Page, name: String) {
            val phone = Phone("a", mutableMapOf("a" to parent, "b" to Page(name, listOf(Row("Off", false), Row("Something else", true)))), reads = false)
            assertEquals(name, "${way.key} is on", turn(phone, way, true))
            assertEquals(listOf(name), phone.doors)
            assertEquals(listOf("b: Off"), phone.changed)
        }
        for ((page, row) in listOf("Battery" to "Power saving", "البطارية" to "توفير الطاقة"))
            check(Way.BATTERY_SAVER, Page(page, listOf(Row(row, to = "b"), Row("Background usage limits"), Row("Battery protection"))), row)
        for ((page, row) in listOf("Notifications" to "Do not disturb", "الإشعارات" to "عدم الإزعاج"))
            check(Way.DND, Page(page, listOf(Row("App notifications"), Row(row, to = "b"), Row("Advanced settings"))), row)
        for ((page, row) in listOf("Connections" to "Flight mode", "الاتصالات" to "وضع الطيران"))
            check(Way.AIRPLANE, Page(page, listOf(Row("Wi-Fi", true, split = true), Row(row, to = "b"))), row)
        for ((page, row) in listOf("Display" to "Eye comfort shield", "الشاشة" to "درع لراحة العينَين"))
            check(Way.NIGHT_LIGHT, Page(page, listOf(Row("Adaptive brightness", true), Row(row, to = "b"))), row)
        // The next page can have a row that is called like another page with this door.
        val modes = Phone("a", mutableMapOf("a" to Page("Modes", listOf(Row("Do Not Disturb", to = "b"))),
            "b" to Page("Do Not Disturb", listOf(Row("Off", false), Row("Notifications")))), reads = false)
        assertEquals("dnd is on", turn(modes, Way.DND, true))
        // A row of the same name on any other page leads nowhere known.
        val phone = Phone("a", mutableMapOf("a" to Page("Search", listOf(Row("Power saving", to = "b"))), "b" to Page("x", emptyList())))
        left(phone, Way.BATTERY_SAVER, true)
        assertEquals(emptyList<String>(), phone.doors)
    }

    private fun display(ar: Boolean, dark: Boolean = false) = Page(if (ar) "الشاشة" else "Display", listOf(
        Row(if (ar) "فاتح" else "Light", !dark), Row(if (ar) "داكن" else "Dark", dark), Row(if (ar) "ضبط الوضع الداكن" else "Dark mode settings"),
        Row(if (ar) "السطوع" else "Brightness", level = 40), Row(if (ar) "السطوع التكيفي" else "Adaptive brightness", true), Row(if (ar) "سطوع إضافي" else "Extra brightness", false),
        Row(if (ar) "سلاسة الحركة" else "Motion smoothness"), Row(if (ar) "درع لراحة العينَين" else "Eye comfort shield", false, split = true), Row(if (ar) "وضع الشاشة" else "Screen mode")))

    @Test fun theDisplayPageHasThreeOfThem() {
        for (ar in listOf(false, true)) {
            val eye = Phone("d", mutableMapOf("d" to display(ar)), reads = false)
            assertEquals("night_light is on", turn(eye, Way.NIGHT_LIGHT, true))
            assertEquals(listOf("d: " + if (ar) "درع لراحة العينَين" else "Eye comfort shield"), eye.changed)
            assertTrue("on a Samsung its Display page comes first", eye.opened.single().samsung)
            val light = Phone("d", mutableMapOf("d" to display(ar)), reads = false)
            assertEquals("brightness is 70%", runBlocking { Ways.brightness("70", light) })
            assertEquals(listOf(if (ar) "السطوع" else "Brightness"), light.changed)
            // Two choices side by side. The fake changes only the pressed one, so the proof is Android's own state.
            val dark = Phone("d", mutableMapOf("d" to display(ar))).apply { target = if (ar) "داكن" else "Dark" }
            assertEquals("dark_mode is on", turn(dark, Way.DARK_MODE, true))
            assertEquals(listOf("d: " + if (ar) "داكن" else "Dark"), dark.changed)
        }
    }

    @Test fun mobileDataAndLocationHaveNeighboursThatDoNotCount() {
        for ((page, title, near) in listOf(Triple("Data usage", "Mobile data", listOf("Data saver", "Mobile data only apps", "Allowed networks for apps")),
            Triple("استخدام البيانات", "بيانات الهاتف المحمول", listOf("موفر البيانات", "تطبيقات بيانات الهاتف المحمول فقط", "الشبكات المسموح بها للتطبيقات")))) {
            val phone = Phone("p", mutableMapOf("p" to Page(page, near.map { Row(it, true) } + Row(title, true))), reads = false)
            assertEquals("mobile_data is off", turn(phone, Way.MOBILE_DATA, false))
            assertEquals(listOf("p: $title"), phone.changed)
        }
        val services = Phone("p", mutableMapOf("p" to Page("Location", listOf(Row("Location services", false), Row("App permissions")))), reads = false)
        left(services, Way.LOCATION, true)
        assertEquals("scanning is another setting", emptyList<String>(), services.changed)
    }

    @Test fun aBareSwitchOnAPageOfAnotherSettingIsNotPressed() {
        for ((way, page, text) in listOf(Triple(Way.WIFI, "Bluetooth", "Wi-Fi"), Triple(Way.BLUETOOTH, "الموقع", "البلوتوث"), Triple(Way.NIGHT_LIGHT, "Power saving", "Eye comfort shield"))) {
            val phone = Phone("p", mutableMapOf("p" to Page(page, listOf(Row("Off", false), Row(text)))), reads = false)
            left(phone, way, true)
            assertEquals(emptyList<String>(), phone.changed)
        }
    }

    @Test fun anAppsNotificationsStillNeedTheUser() {
        for ((page, title) in listOf("App notifications" to "Allow notifications", "إشعارات التطبيق" to "السماح بالإشعارات")) {
            val phone = Phone("p", mutableMapOf("p" to Page(page, listOf(Row(title, true), Row("Chrome")))), reads = false)
            assertTrue("confirmation" in assertThrows(HandedOver::class.java) { turn(phone, Way.NOTIFICATIONS, false, "Chrome") }.message!!)
            assertEquals(emptyList<String>(), phone.changed)
        }
    }

    @Test fun theUserCanTurnThemOffWithoutBeingAskedAgain() {
        fun phone(title: String, on: Boolean = true, asked: Boolean = true, app: String = "Chrome") =
            Phone("p", mutableMapOf("p" to Page("App notifications", listOf(Row(title, on), Row(app), Row("Allow sound and vibration", true)))), reads = false, asked = asked)
        for (title in listOf("Allow notifications", "السماح بالإشعارات", "Allow notifications · On")) {
            val phone = phone(title)
            assertEquals("notifications for \"Chrome\" is off", turn(phone, Way.NOTIFICATIONS, false, "Chrome"))
            assertEquals(listOf("p: $title"), phone.changed)
            assertEquals("the press that checks the state again", 1, phone.off)
        }
        fun asks(why: String, phone: Phone, on: Boolean = false) {
            assertThrows(why, HandedOver::class.java) { turn(phone, Way.NOTIFICATIONS, on, "Chrome") }
            assertEquals(why, 0, phone.changed.size + phone.off)
        }
        asks("a model chose it", phone("Allow notifications", asked = false))
        asks("turning them on", phone("Allow notifications", on = false), on = true)
        asks("another word of the row", phone("Allow notifications · Delete history"))
        asks("a page about another app", phone("Allow notifications", app = "Maps"))
        asks("another title with that word", phone("Allow notifications from bubbles"))
        assertEquals("already off", 0, phone("Allow notifications", on = false).also { turn(it, Way.NOTIFICATIONS, false, "Chrome") }.changed.size)
    }

    @Test fun onlyThatTitleWhileItIsOnIsExcused() {
        for (title in listOf("Allow notifications", "السماح بالإشعارات · قيد التشغيل")) {
            assertTrue(Ways.turnsOff(title, true))
            for (state in listOf(false, null)) assertFalse(Ways.turnsOff(title, state))
            assertEquals(Rules.Ask.NOTHING, Rules.ask(Ways.withoutAllow(listOf(title)), ""))
        }
        for (title in listOf("Allow", "السماح", "Allow location", "Allow notifications?", "Install")) {
            assertFalse(title, Ways.turnsOff(title, true))
            assertEquals(title, Rules.ask(listOf(title), ""), Rules.ask(Ways.withoutAllow(listOf(title)), ""))
        }
        assertEquals(Rules.Ask.CONFIRM, Rules.ask(Ways.withoutAllow(listOf("Allow notifications", "Allow notifications · Uninstall")), ""))
    }

    @Test fun noTitleMeansTwoSettingsOrANeighbour() {
        val all = Way.entries.filter { it != Way.NOTIFICATIONS }.associateWith { it.titles("") } + (Way.NOTIFICATIONS to Way.NOTIFICATIONS.titles("Chrome"))
        for ((a, one) in all) for ((b, two) in all) if (a != b) assertEquals("$a and $b", emptySet<String>(), one intersect two)
        for (near in listOf("Data saver", "موفر البيانات", "Mobile data only apps", "Mobile Hotspot", "Auto Hotspot", "Wi-Fi Direct", "Intelligent Wi-Fi", "Dark mode settings", "ضبط الوضع الداكن",
            "Dark mode schedule", "جدول الوضع الداكن", "Adaptive brightness", "السطوع التكيفي", "Extra brightness", "سطوع إضافي", "Location services", "خدمات الموقع", "App permissions", "Battery protection",
            "حماية البطارية", "Wireless power sharing", "مشاركة الطاقة لاسلكياً", "Background usage limits", "App notifications", "إشعارات التطبيق", "Turn on as scheduled", "Always On Display"))
            assertEquals(near, emptyList<Way>(), Way.entries.filter { it.calls(near) })
        // Android's own pages, as recorded: a switch belongs to one setting at most.
        val records = JSONArray(javaClass.getResourceAsStream("/settings_titles.json")!!.readBytes().toString(Charsets.UTF_8))
        for (i in 0 until records.length()) records.getJSONObject(i).let { r ->
            val rows = r.optJSONArray("rows")?.let { a -> List(a.length()) { a.getString(it).substringAfter(": ") } }.orEmpty()
            for (text in rows + r.optString("switch")) assertTrue(text, Way.entries.count { it.calls(text) } <= 1)
        }
    }

    @Test fun otherPhonesDoNotLookOnTheDisplayPage() {
        assertEquals(listOf(true, false), Way.NIGHT_LIGHT.pages.map { it.samsung })
        assertEquals(1, Way.entries.sumOf { way -> way.pages.count { it.samsung } })
    }

    /** Samsung's own apps open by the name under their icon, so they need no entry of their own. */
    @Test fun samsungAppsOpenByTheirLabel() {
        val apps = AppNames(listOf("الضبط" to SETTINGS, "المعرض" to "com.sec.android.gallery3d", "ملفاتي" to "com.sec.android.app.myfiles", "الساعة" to "com.sec.android.app.clockpackage",
            "الإنترنت" to "com.sec.android.app.sbrowser"))
        for ((text, app) in mapOf("افتح الضبط" to SETTINGS, "افتح المعرض" to "com.sec.android.gallery3d", "افتح ملفاتي" to "com.sec.android.app.myfiles",
            "افتح الساعة" to "com.sec.android.app.clockpackage", "افتح الإنترنت" to "com.sec.android.app.sbrowser")) assertEquals(text, "open \"$app\"", QuickRequest.command(text, false, apps))
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
        val turned = mapOf("Off" to "On", "غير مفعل" to "مفعل", "إيقاف التشغيل" to "قيد التشغيل")
    }
}
