package app.jusvoq.android

import app.jusvoq.android.WayScreen.Part
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Issue #75. Every way on the real pages of Android 17, 13 and 11 in English and Arabic. settings_titles.json holds what an
 * emulator showed and what a press did there. Two things were not recorded and are added here: the page behind "Connection
 * preferences" (only its rows are known) and the brightness row of the Display page, whose title is from Android's strings.
 */
class WayTitlesTest {
    private val records = JSONArray(javaClass.getResourceAsStream("/settings_titles.json")!!.readBytes().toString(Charsets.UTF_8))
        .let { all -> (0 until all.length()).map(all::getJSONObject) }

    private fun JSONObject.text(key: String) = optString(key)
    private fun JSONObject.list(key: String) = optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

    private val pages = mapOf(
        android.provider.Settings.Panel.ACTION_WIFI to "panel.WIFI", android.provider.Settings.ACTION_WIFI_SETTINGS to "WIFI",
        android.provider.Settings.ACTION_BLUETOOTH_SETTINGS to "BLUETOOTH", android.provider.Settings.ACTION_DISPLAY_SETTINGS to "DISPLAY",
        android.provider.Settings.ACTION_NIGHT_DISPLAY_SETTINGS to "NIGHT_DISPLAY", android.provider.Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS to "ZEN_PRIORITY",
        android.provider.Settings.ACTION_AUTO_ROTATE_SETTINGS to "AUTO_ROTATE", android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS to "BATTERY_SAVER",
        android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS to "AIRPLANE", android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS to "LOCATION",
        android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS to "APP_NOTIFICATION", android.provider.Settings.ACTION_DATA_USAGE_SETTINGS to "DATA_USAGE",
    )
    private val deepBluetooth = "BLUETOOTH, two taps deeper"
    private val turns = mapOf("Turn on now" to "Turn off now", "التفعيل الآن" to "الإيقاف الآن")

    private inner class Real(val api: Int, val lang: String, val way: Way?, val public: Boolean, val without: Set<String> = emptySet()) : WayPhone {
        var clock = 0L
        var page = ""
        var dialog = false
        val flipped = HashSet<String>()
        val changes = mutableListOf<String>()
        val rows = mutableListOf<String>()
        var backs = 0
        var level = 40

        fun on(page: String) = records.filter { it.getInt("api") == api && it.text("lang") == lang && it.text("page") == page }
        private val english = lang == "en"

        /** The one control this way is about, from the record itself and not from the titles in the app. */
        val target: JSONObject? get() = when (way) {
            Way.BLUETOOTH -> on(deepBluetooth).single()
            Way.WIFI -> on("panel.WIFI").single()
            Way.DND -> (on("DND_DEEP") + on("ZEN_PRIORITY")).first { it.text("kind") == "button" }
            Way.DARK_MODE -> on("DISPLAY").first { "Dark" in it.text("switch") || "الداكن" in it.text("switch") }
            Way.AUTO_ROTATE -> (on("AUTO_ROTATE") + on("DISPLAY")).first { "otate" in it.text("switch") || "تدوير" in it.text("switch") }
            Way.BATTERY_SAVER -> on("BATTERY_SAVER").first { it.text("kind") == "button" || it.text("switch").startsWith("Use") || it.text("switch").startsWith("استخدام") }
            Way.AIRPLANE -> on("AIRPLANE").first { it.text("switch").let { s -> "Airplane" in s || "وضع" in s } }
            Way.LOCATION -> on("LOCATION").single()
            Way.NOTIFICATIONS -> on("APP_NOTIFICATION").first { "YouTube" in it.text("switch") }
            Way.MOBILE_DATA -> on("DATA_USAGE").single()
            Way.NIGHT_LIGHT, null -> null
        }
        private var real: Boolean? = target?.optBoolean("on", false)
        val start = real

        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override suspend fun ready() {}
        override fun light(): Int? = null
        override fun state(way: Way) = real.takeIf { public && way !in setOf(Way.NIGHT_LIGHT, Way.NOTIFICATIONS, Way.MOBILE_DATA) }
        override suspend fun more() = false
        override suspend fun back(times: Int): Boolean { backs = times; return true }

        override suspend fun open(page: WayPage): String? {
            val name = pages.getValue(page.action)
            if (name in without || on(name).none { it.optBoolean("resolves") }) return null
            this.page = name
            return SETTINGS
        }

        private fun state(r: JSONObject) = r.optBoolean("on") != (r.text("switch") in flipped)

        private fun shown(): Pair<List<Part>, List<String>> {
            if (page == "connection") return on(deepBluetooth).single().list("path").let { listOf(Part(1, it[1])) to listOf(it[0]) }
            val here = on(page)
            val parts = here.filter { it.optBoolean("visible") }.flatMap { r ->
                val title = r.text("switch")
                when (r.text("kind")) {
                    "button" -> listOf(Part(title.hashCode(), if (title in flipped) turns.getValue(title) else title))
                    "row+switch" -> listOf(Part(-title.hashCode(), title), Part(title.hashCode(), title, state(r)))
                    else -> listOf(Part(title.hashCode(), title, state(r)))
                }
            }
            val others = here.flatMap { it.list("rows") }.distinct().map { it.substringBefore(": ") to it.substringAfter(": ") }
            val known = here.map { it.text("switch") }.toSet()
            val more = others.filter { (kind, words) -> kind == "button" && words !in known }.map { (_, words) -> Part(words.hashCode(), words) }
            val slider = others.filter { it.first == "slider" }.map { Part(9, it.second, level = level, pressable = false) }
            val row = if (page == "DISPLAY") listOf(Part(8, if (english) "Brightness level" else "مستوى السطوع")) else emptyList()
            return parts + more + slider + row to here.map { it.text("title") } + others.filter { it.first !in setOf("button", "slider") }.map { it.second }
        }

        override suspend fun look(): WayScreen {
            clock += 20
            val (parts, words) = shown()
            if (page == "BRIGHTNESS_DIALOG") return if (parts.isEmpty()) WayScreen("", emptyList()) else WayScreen("com.android.systemui", parts, words)
            if (dialog) return WayScreen(SETTINGS, listOf(Part(70, "Cancel"), Part(71, "Turn on")))
            return WayScreen(SETTINGS, parts, words)
        }

        override suspend fun press(part: Part) {
            val path = on(deepBluetooth).single().list("path")
            val next = when {
                part.on != null -> null
                page == "BLUETOOTH" && part.title.startsWith(path[0]) -> "connection"
                page == "connection" && part.title == path[1] -> deepBluetooth
                page == "ZEN_PRIORITY" && on("DND_DEEP").any { it.text("title") == part.title } -> "DND_DEEP"
                page == "DISPLAY" && part.id == 8 -> "BRIGHTNESS_DIALOG"
                else -> null
            }
            if (next != null) { page = next; rows += part.title; return }
            val record = on(page).firstOrNull { it.optBoolean("visible") && it.text("switch").hashCode() == part.id } ?: throw AssertionError("pressed the row \"${part.title}\" on $page")
            changes += record.text("switch")
            if (record.text("toggles") == "asks first") { dialog = true; return }
            if (!flipped.add(record.text("switch"))) flipped -= record.text("switch")
            if (record.text("switch") == target?.text("switch")) real = !real!!
            if (record.text("toggles") == "notice after") dialog = true
        }

        override suspend fun set(part: Part, percent: Int) { changes += part.title; level = percent }
    }

    private enum class End { PHONE, TAP, MODEL }

    private fun end(run: suspend () -> String): Pair<End, String> = try {
        End.PHONE to runBlocking { run() }
    } catch (e: ActionFailed) {
        (if (e is HandedOver) End.MODEL else { assertEquals(Ways.KEPT, e.message); End.TAP }) to e.message!!
    }

    private val expected = mapOf(
        "wifi" to listOf(End.PHONE, End.PHONE, End.PHONE), "bluetooth" to listOf(End.PHONE, End.PHONE, End.PHONE), "mobile_data" to listOf(End.PHONE, End.PHONE, End.PHONE),
        "dark_mode" to listOf(End.PHONE, End.PHONE, End.PHONE), "dnd" to listOf(End.TAP, End.PHONE, End.PHONE),
        // Android 13 asks first. Its question is readable, so the model or the user can answer it.
        "battery_saver" to listOf(End.PHONE, End.MODEL, End.PHONE), "airplane" to listOf(End.TAP, End.PHONE, End.PHONE),
        "auto_rotate" to listOf(End.PHONE, End.PHONE, End.PHONE),
        // No page takes the documented request on any of them.
        "night_light" to listOf(End.MODEL, End.MODEL, End.MODEL), "location" to listOf(End.PHONE, End.PHONE, End.PHONE),
        "notifications" to listOf(End.PHONE, End.PHONE, End.PHONE), Ways.BRIGHTNESS to listOf(End.TAP, End.PHONE, End.PHONE),
    )

    @Test fun everyWayOnEveryRecordedPhone() {
        assertEquals(Way.entries.map { it.key }.toSet() + Ways.BRIGHTNESS, expected.keys)
        for (way in Way.entries) for ((i, api) in APIS.withIndex()) for (lang in LANGUAGES) for (public in listOf(true, false)) {
            val name = "${way.key} $api $lang public=$public"
            val phone = Real(api, lang, way, public)
            val on = !(phone.start ?: false)
            val (end, said) = end { Ways.turn(way, on, if (way == Way.NOTIFICATIONS) "YouTube" else "", api, phone) }
            // Real phones always report the location. Without that, a notice over the switch leaves no proof of the change.
            val blind = !public && phone.target?.text("toggles") == "notice after"
            assertEquals("$name: $said", if (blind) End.MODEL else expected.getValue(way.key)[i], end)
            assertEquals("$name: the right control and only once", if (end == End.PHONE || phone.dialog) listOf(phone.target!!.text("switch")) else emptyList<String>(), phone.changes)
            if (end == End.PHONE) assertNotNull(name, Ways.said(said, true)) else assertEquals("$name: the page stays open", 0, phone.backs)
        }
    }

    @Test fun brightnessOnEveryRecordedPhone() {
        for ((i, api) in APIS.withIndex()) for (lang in LANGUAGES) {
            if (Real(api, lang, null, true).on("BRIGHTNESS_DIALOG").isEmpty()) continue
            val phone = Real(api, lang, null, true)
            val (end, said) = end { Ways.brightness("80", phone) }
            assertEquals("$api $lang $said", expected.getValue(Ways.BRIGHTNESS)[i], end)
            assertEquals(if (end == End.PHONE) 80 else 40, phone.level)
        }
    }

    @Test fun bluetoothGoesThroughTwoRowsAndNoFurther() {
        for (api in APIS) for (lang in LANGUAGES) {
            val phone = Real(api, lang, Way.BLUETOOTH, true)
            end { Ways.turn(Way.BLUETOOTH, !phone.start!!, "", api, phone) }
            assertEquals(2, phone.rows.size)
            assertEquals("the page and both rows", 3, phone.backs)
        }
        assertTrue(Way.entries.all { it.doors.size <= 2 })
    }

    @Test fun aDialogBeforeTheChangeIsNoRefusalAndOneAfterItIsDone() {
        val (_, asks) = end { Ways.turn(Way.BATTERY_SAVER, true, "", 33, Real(33, "en", Way.BATTERY_SAVER, true)) }
        assertTrue(asks, "may ask" in asks && "leave it to the user" in asks)
        val phone = Real(37, "en", Way.LOCATION, true)
        assertEquals("location is off. A notice from Android is open", end { Ways.turn(Way.LOCATION, false, "", 37, phone) }.second)
        assertEquals("the notice is for the user to read", 0, phone.backs)
        assertEquals("location is off", end { Ways.turn(Way.LOCATION, false, "", 33, Real(33, "en", Way.LOCATION, true)) }.second)
    }

    @Test fun withoutThePanelTheWifiPageOf17IsLeftToTheUser() {
        for (lang in LANGUAGES) for ((i, api) in APIS.withIndex()) {
            val (end, said) = end { Ways.turn(Way.WIFI, false, "", api, Real(api, lang, Way.WIFI, public = false, without = setOf("panel.WIFI"))) }
            assertEquals("$api $lang $said", listOf(End.TAP, End.PHONE, End.PHONE)[i], end)
        }
    }

    @Test fun neighboursOnTheSamePageNeverMatch() {
        val data = Way.MOBILE_DATA.titles("")
        val near = records.filter { it.text("page") == "DATA_USAGE" }.flatMap { it.list("rows") }.map { it.substringAfter(": ") }
        assertTrue(near.any { it.startsWith("Data Saver") } && near.any { it.startsWith("Mobile data usage") } && near.any { it.startsWith("توفير البيانات") })
        for (title in near) assertFalse(title, Ways.title(title) in data)
        for (title in listOf("Turn off when charged", "إيقاف الميزة عندما يكون الجهاز مشحونًا")) assertFalse(Ways.title(title) in Way.BATTERY_SAVER.titles(""))
        assertFalse(Ways.title("General notifications") in Way.NOTIFICATIONS.titles("YouTube"))
        assertFalse(Ways.title("All YouTube Music notifications") in Way.NOTIFICATIONS.titles("YouTube"))
    }

    @Test fun realHyphensAndDirectionMarksAreTheSameName() {
        val wifi = records.map { it.text("switch") }.filter { it.contains("Fi") }.distinct()
        assertTrue("a non-breaking hyphen", wifi.any { '\u2011' in it })
        for (title in wifi) for (mark in listOf("", "\u200f", "\u200e", "\u2068")) {
            val plain = title.replace('\u2011', '-')
            assertEquals(title, Titles.key(plain), Titles.key(mark + title))
            assertEquals(title, 0, ScreenText.meant(plain, listOf(ScreenText.Called("$mark$title · x", "", false, true, listed = true))))
        }
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
        val APIS = listOf(37, 33, 30)
        val LANGUAGES = listOf("en", "ar")
    }
}
