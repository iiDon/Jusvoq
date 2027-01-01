package app.jusvoq.android

import android.annotation.SuppressLint
import android.provider.Settings

/** One documented page. [since]: the first Android version that has it. */
internal class WayPage(val action: String, val since: Int = 30, val forApp: Boolean = false,
    /** It only leads to the next page, so it need not stay behind it. That saves one Back at the end. */
    val passing: Boolean = false,
    /** Only a Samsung phone is known to have the switch there. */
    val samsung: Boolean = false)

/**
 * A row that leads to the switch, on a page with one of the names in [page]. Both are exact titles. The next page must have
 * replaced this one before anything else is pressed.
 */
internal class WayDoor(val page: String, val row: String)

/**
 * A setting people change often: its documented Settings pages, the best first, and the exact titles its one switch can have.
 * [stock]: from Android's own Settings strings and as read on Android 11, 13 and 17, in English and Arabic. [maker]: what phone makers write. Those are not
 * verified on a device. Samsung's are from its manuals for Android 13 to 17 and its support pages, listed in docs/samsung-settings.md. A wrong title only means that the model takes over, because nothing else is ever pressed.
 */
@SuppressLint("InlinedApi") // [WayPage.since] keeps a page away from versions without it.
internal enum class Way(
    val en: String, val ar: String, val pages: List<WayPage>, stock: String, maker: String = "",
    /** Two buttons that take turns instead of a switch: the one that turns it on, the one that turns it off. */
    val buttons: Pair<String, String>? = null,
    /** Two choices side by side instead of a switch: on, off. */
    val choices: Pair<String, String>? = null,
    /** The switch can be further down on its page. */
    val scrolls: Boolean = false,
    /** On the way from the page to the switch, at most two. */
    val doors: List<WayDoor> = emptyList(),
    /** Names of pages that hide this switch from apps like this one since [Ways.HIDES], although a finger can press it. */
    val hiddenOn: String = "",
) {
    // https://developer.android.com/reference/android/provider/Settings.Panel#ACTION_WIFI
    // https://developer.android.com/reference/android/provider/Settings#ACTION_WIFI_SETTINGS
    WIFI("Wi-Fi", "الواي فاي", listOf(WayPage(Settings.Panel.ACTION_WIFI), WayPage(Settings.ACTION_WIFI_SETTINGS)),
        "Wi-Fi|Use Wi-Fi|استخدام Wi-Fi", "WLAN|Use WLAN|واي فاي|الواي فاي|شبكة Wi-Fi", hiddenOn = "Internet|الإنترنت"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_BLUETOOTH_SETTINGS
    BLUETOOTH("Bluetooth", "البلوتوث", listOf(WayPage(Settings.ACTION_BLUETOOTH_SETTINGS, passing = true)),
        "Bluetooth|Use Bluetooth|بلوتوث|استخدام البلوتوث", "البلوتوث",
        // Android's own page lists the devices. Makers with the switch on that page never get here.
        doors = listOf(WayDoor("Connected devices|الأجهزة المتّصلة", "Connection preferences|إعدادات الاتصال المفضّلة"),
            WayDoor("Connection preferences|إعدادات الاتصال المفضّلة", "Bluetooth|بلوتوث"))),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_DATA_USAGE_SETTINGS
    MOBILE_DATA("Mobile data", "بيانات الجوال", listOf(WayPage(Settings.ACTION_DATA_USAGE_SETTINGS)),
        // Samsung: Data usage → "Mobile data" / "بيانات الهاتف المحمول".
        "Mobile data|بيانات الجوّال", "Cellular data|بيانات الهاتف المحمول|بيانات الهاتف"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_DISPLAY_SETTINGS
    DARK_MODE("Dark mode", "الوضع الداكن", listOf(WayPage(Settings.ACTION_DISPLAY_SETTINGS)),
        "Dark theme|Use Dark theme|المظهر الداكن|استخدام المظهر الداكن", "Dark mode|الوضع الداكن", choices = "Dark|داكن" to "Light|فاتح", scrolls = true),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_ZEN_MODE_PRIORITY_SETTINGS
    DND("Do Not Disturb", "عدم الإزعاج", listOf(WayPage(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)),
        "Do Not Disturb|وضع عدم الإزعاج", "Use Do Not Disturb|عدم الإزعاج", buttons = "Turn on now|التفعيل الآن" to "Turn off now|الإيقاف الآن",
        // Samsung has the row on its Notifications page.
        doors = listOf(WayDoor("Modes|الأوضاع|Priority Modes|الأوضاع ذات الأولوية|Notifications|الإشعارات", "Do Not Disturb|عدم الإزعاج|وضع عدم الإزعاج")),
        hiddenOn = "Do Not Disturb|عدم الإزعاج"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_BATTERY_SAVER_SETTINGS
    BATTERY_SAVER("Battery saver", "توفير البطارية", listOf(WayPage(Settings.ACTION_BATTERY_SAVER_SETTINGS)),
        "Use Battery Saver|استخدام ميزة توفير شحن البطارية|استخدام الوضع توفير شحن البطارية",
        "Battery Saver|توفير شحن البطارية|Power saving|Power saving mode|توفير الطاقة|وضع توفير الطاقة",
        buttons = "Turn on now|التفعيل الآن" to "Turn off now|إيقاف الميزة الآن|الإيقاف الآن",
        // Samsung: Battery → Power saving.
        doors = listOf(WayDoor("Battery|البطارية", "Power saving|توفير الطاقة"))),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_AIRPLANE_MODE_SETTINGS
    AIRPLANE("Airplane mode", "وضع الطيران", listOf(WayPage(Settings.ACTION_AIRPLANE_MODE_SETTINGS)),
        "Airplane mode|وضع الطيران|وضع الطائرة", "Aeroplane mode|Flight mode|نمط الطيران", scrolls = true,
        // Samsung: Connections, with the switch in its row. Older ones have it one page further.
        doors = listOf(WayDoor("Connections|الاتصالات", "Airplane mode|Flight mode|وضع الطيران")), hiddenOn = "Network & internet|الشبكة والإنترنت"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_AUTO_ROTATE_SETTINGS
    AUTO_ROTATE("Auto-rotate", "التدوير التلقائي", listOf(WayPage(Settings.ACTION_AUTO_ROTATE_SETTINGS, since = 31), WayPage(Settings.ACTION_DISPLAY_SETTINGS)),
        "Use auto-rotate|Auto-rotate screen|استخدام التدوير التلقائي|التدوير التلقائي للشاشة|تدوير الشاشة تلقائيًا", "Auto-rotate|Auto rotate|التدوير التلقائي", scrolls = true),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_NIGHT_DISPLAY_SETTINGS
    NIGHT_LIGHT("Night light", "الإضاءة الليلية",
        // Samsung's own is on the Display page. Android's page could be another feature there, so it comes second.
        listOf(WayPage(Settings.ACTION_DISPLAY_SETTINGS, samsung = true), WayPage(Settings.ACTION_NIGHT_DISPLAY_SETTINGS)),
        "Use Night Light|استخدام ميزة الإضاءة الليلية", "Night Light|الإضاءة الليلية|Eye comfort shield|درع لراحة العينين",
        buttons = "Turn on now|التفعيل الآن" to "Turn off now|الإيقاف الآن", scrolls = true,
        doors = listOf(WayDoor("Display|الشاشة", "Eye comfort shield|درع لراحة العينين"))),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_LOCATION_SOURCE_SETTINGS
    LOCATION("Location", "الموقع", listOf(WayPage(Settings.ACTION_LOCATION_SOURCE_SETTINGS)),
        "Use location|استخدام الموقع الجغرافي", "Location|الموقع|الموقع الجغرافي"), // "Location services" is a row of its own there, for Wi-Fi and Bluetooth scanning.
    // https://developer.android.com/reference/android/provider/Settings#ACTION_APP_NOTIFICATION_SETTINGS
    NOTIFICATIONS("Notifications", "الإشعارات", listOf(WayPage(Settings.ACTION_APP_NOTIFICATION_SETTINGS, forApp = true)),
        "All %s notifications|جميع إشعارات %s", "Allow notifications|Show notifications|السماح بالإشعارات|عرض الإشعارات");

    val key = name.lowercase()
    private val all = Ways.keys(stock) + Ways.keys(maker)

    /** [name] is one of the titles of this setting. */
    fun calls(name: String) = Ways.title(name) in all

    /** The titles that count for [app], the label of the one app meant. */
    fun titles(app: String) = if (this == NOTIFICATIONS) all.map { it.replace("%s", Ways.title(app)) }.toSet() else all

    /** What the page must show when the title of a control says too little. For an app's notifications that is the app. */
    fun proof(app: String) = if (this == NOTIFICATIONS) setOf(Ways.title(app)) else all

    companion object {
        fun of(key: String) = entries.find { it.key == key }
    }
}

/** One look at the screen, without Android types. [app]: the package in front, empty when nothing can be read. [page]: what its page is called. [view]: its layout. */
internal class WayScreen(val app: String, val parts: List<Part>, words: List<String> = emptyList(), val texts: String = "", val page: String = "", val view: String = "") {
    /**
     * [on]: the state of a switch, null for anything else. [level]: a slider in percent. [front]: in the window that has the
     * focus, so no dialog lies over it. [names]: everything that can make it sensitive.
     */
    data class Part(val id: Int, val title: String, val on: Boolean? = null, val level: Int? = null, val pressable: Boolean = true,
        val enabled: Boolean = true, val front: Boolean = true, val names: List<String> = listOf(title), val tab: Tab? = null)

    /** One of several side by side, of which exactly one is selected. [bar]: the same number for the same tabs. [name]: see [Titles.tab]. */
    data class Tab(val bar: Int, val name: String, val selected: Boolean)

    /** The selected tab of each bar in the window in front. A bar that is there twice proves nothing. */
    val selected: Map<Int, String> by lazy {
        parts.filter { it.front && it.tab?.selected == true }.mapNotNull { it.tab }.groupBy { it.bar }.filterValues { it.size == 1 }.mapValues { it.value[0].name }
    }

    /** Everything the page says apart from the tabs of [bar]. */
    fun beside(bar: Int?): Set<String> = titles - parts.filter { it.tab != null && it.tab.bar == bar }.map { Ways.title(it.title) }.toSet()

    val titles = (parts.map { it.title } + words).mapTo(HashSet(), Ways::title)
}

/** The phone's side of a way. Every function may throw [ActionFailed]. */
internal interface WayPhone {
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** Until something changed since the last look, at most [ms]. */
    suspend fun change(ms: Long) = sleep(ms)
    /** Waits while the user is still talking. Throws when they corrected or stopped the request, or the phone was locked. */
    suspend fun ready()
    /** Requests the page and returns the app that shows it. Null when this phone has no such page, and then nothing happened. */
    suspend fun open(page: WayPage): String?
    suspend fun look(): WayScreen
    /** The state as Android itself reports it to every app, or null when it does not. */
    fun state(way: Way): Boolean?
    /** Android's own number for the brightness, or null when it changes by itself. */
    fun light(): Int?
    /** The user asked for exactly this in a complete sentence of their own. False for everything a model chose. */
    val asked: Boolean get() = false
    suspend fun press(part: WayScreen.Part)
    /** Presses the switch [part] of an app's notifications only while it is still on. See [Ways.turnsOff]. */
    suspend fun pressOff(part: WayScreen.Part) = press(part)
    suspend fun set(part: WayScreen.Part, percent: Int)
    /** One page further down. False when there is no more. */
    suspend fun more(): Boolean
    /** Goes back at most [times] steps, and says whether the app the user was in is in front again. */
    suspend fun back(times: Int): Boolean
}

/** The phone did what it could and the model goes on from here. The message says exactly what was done. */
internal class HandedOver(message: String) : ActionFailed("$START $message") {
    companion object { const val START = "Not finished by the phone itself." }
}

/** Changes one common setting without a model: open its page, find its one switch, press it at most once and read it back. */
internal object Ways {
    /** Titles are compared like the name of a press, and without the quotes Android puts around names of features. */
    fun title(text: String) = Titles.key(Titles.of(text)).replace("\"", "").replace(Regex(" +"), " ").trim()

    /** Titles separated by "|". */
    fun keys(titles: String) = titles.split('|').filter { it.isNotEmpty() }.map(::title).toSet()

    private const val LOOK_MS = 120L
    /** Between two looks at the state after the press. */
    private const val CHECK_MS = 60L
    /** A switch can jump and fall back. Where only the page tells, it must stay this long. */
    const val HOLD_MS = 250L
    private const val AGAIN_MS = 600L
    /** A page that shows something and no longer changes will not show the switch either. */
    private const val STILL_MS = 1_000L
    private const val PAGE_MS = 4_000L
    private const val CHANGE_MS = 3_000L
    private const val SCROLLS = 3
    private const val SYSTEM_UI = "com.android.systemui"

    // ---- finding it ----

    private sealed interface Found
    /** [on]: the state now. [press]: what to press to change it. */
    private data class One(val on: Boolean, val press: WayScreen.Part) : Found
    private data class Slider(val part: WayScreen.Part) : Found
    /** A row that leads there. */
    private data class Door(val part: WayScreen.Part) : Found
    private data object None : Found
    private data object Several : Found
    /** It is there, but under another window. */
    private data object Covered : Found
    /** The page shows another state than Android reports. */
    private data object Unclear : Found
    /** Android shows a window here that it hides from apps. */
    private data object Unreadable : Found

    private fun Found.same(o: Found) = when (this) {
        is One -> o is One && on == o.on && press.id == o.press.id
        is Slider -> o is Slider && part.id == o.part.id && part.level == o.part.level
        is Door -> o is Door && part.id == o.part.id
        else -> false
    }

    /**
     * Android can build a row anew while its page settles. With the same title and state, and still alone, it is the same one.
     * [find] refuses several. Null when it really is another one now.
     */
    private suspend fun again(first: Found, front: String, phone: WayPhone, find: (WayScreen) -> Found): Pair<Found, WayScreen>? {
        val end = phone.now() + AGAIN_MS
        while (true) {
            val s = phone.look()
            val now = if (s.app == front) find(s) else None
            if (now.same(first) || first is One && now is One && now.on == first.on && title(now.press.title) == title(first.press.title) ||
                first is Door && now is Door && title(now.part.title) == title(first.part.title)) return now to s
            if (phone.now() >= end) return null
            phone.sleep(LOOK_MS)
        }
    }

    private val states = Ways.keys("On|Off|مفعّل|غير مفعّل|مفعّلة|غير مفعّلة|تشغيل|إيقاف|قيد التشغيل|قيد الإيقاف|إيقاف التشغيل")

    private fun find(way: Way, app: String, s: WayScreen): Found {
        val front = found(way, app, s, s.parts.filter { it.front })
        return if (front == None && found(way, app, s, s.parts) != None) Covered else front
    }

    private fun found(way: Way, app: String, s: WayScreen, parts: List<WayScreen.Part>): Found {
        val known = way.titles(app)
        val here = way.proof(app).any { it in s.titles }
        // "Allow notifications" belongs to whichever app the page is about, so the page must name it.
        val named = parts.filter { it.on != null && title(it.title) in known }.filter { way != Way.NOTIFICATIONS || here || title(app) in title(it.title) }
        if (named.size > 1) return Several
        named.singleOrNull()?.let { return One(it.on!!, it) }
        fun among(titles: String) = Ways.keys(titles).let { keys -> parts.filter { it.pressable && title(it.title) in keys } }
        way.choices?.let { (on, off) ->
            val a = among(on).filter { it.on != null }
            val b = among(off).filter { it.on != null }
            if (a.size > 1 || b.size > 1) return Several
            if (a.size == 1 && b.size == 1 && a[0].on != b[0].on) return One(a[0].on!!, if (a[0].on!!) b[0] else a[0])
        }
        // "On" and "Turn on now" belong to whatever the page is about.
        if (!here || s.page.isNotEmpty() && !way.calls(s.page) && Way.entries.any { it.calls(s.page) }) return None
        way.buttons?.let { (on, off) ->
            val a = among(on).filter { it.on == null }
            val b = among(off).filter { it.on == null }
            if (a.size + b.size > 1) return Several
            (a + b).singleOrNull()?.let { return One(a.isEmpty(), it) }
        }
        // Some makers write only "On" or "Off" on the switch, under the name of the page.
        return parts.filter { it.on != null && title(it.title) in states }.singleOrNull()?.let { One(it.on!!, it) } ?: None
    }

    private fun WayScreen.shows(names: String) = keys(names).any { it in titles }

    private fun door(door: WayDoor, s: WayScreen): Found {
        if (!s.shows(door.page)) return None
        val rows = keys(door.row).let { keys -> s.parts.filter { it.front && it.pressable && it.on == null && it.level == null && title(it.title) in keys } }
        return if (rows.size > 1) Several else rows.singleOrNull()?.let(::Door) ?: None
    }

    // Android's own slider is in a small window of its own, behind this row of the Display page.
    private val sliders = Ways.keys("Display brightness|سطوع الشاشة|Brightness|السطوع|Brightness level|مستوى السطوع")
    private val doors = Ways.keys("Brightness level|مستوى السطوع")

    private fun slider(s: WayScreen): Found {
        fun of(parts: List<WayScreen.Part>): Found {
            val found = parts.filter { it.level != null && title(it.title) in sliders }
            if (found.size > 1) return Several
            found.singleOrNull()?.let { return Slider(it) }
            return parts.filter { it.level == null && it.on == null && it.pressable && title(it.title) in doors }.let { if (it.size > 1) Several else it.singleOrNull()?.let(::Door) ?: None }
        }
        val front = of(s.parts.filter { it.front })
        return if (front == None && of(s.parts) != None) Covered else front
    }

    // ---- running it ----

    private suspend fun open(what: String, pages: List<WayPage>, sdk: Int, phone: WayPhone): String =
        pages.filter { it.since <= sdk }.firstNotNullOfOrNull { phone.open(it) } ?: throw HandedOver("This phone has no direct page for $what. Nothing was opened or pressed.")

    /** The same answer twice in a row, so a page that is still loading its state is not believed. Null: the page shows no such thing. */
    private suspend fun await(what: String, apps: Set<String>, scrolls: Boolean, phone: WayPhone, done: String = UNTOUCHED, find: (WayScreen) -> Found): Found? {
        var end = phone.now() + PAGE_MS
        var since = phone.now()
        var left = if (scrolls) SCROLLS else 0
        var last: Found = None
        var before: List<Any?>? = null
        while (true) {
            val s = phone.look()
            val here = s.app in apps
            val found = if (here) find(s) else None
            if (found.same(last)) return found
            last = found
            val shown = listOf(s.app) + s.parts.map { it.title to it.on }
            if (shown != before) since = phone.now()
            before = shown
            val still = here && s.parts.isNotEmpty() && phone.now() - since >= STILL_MS
            if (still && found == None && left > 0) {
                left = if (phone.more()) left - 1 else 0
                since = phone.now()
                end += STILL_MS
            } else if (still || phone.now() >= end) {
                if (here && found == None) return null
                if (s.app.isEmpty() && done != UNTOUCHED) return Unreadable
                throw HandedOver("Requested the page for $what. " + when {
                    !here -> "Another app or an unreadable window is in front."
                    found == Several -> "Several controls have that name."
                    found == Covered -> "Another window is in front of its control."
                    found == Unclear -> "The page shows another state than Android reports."
                    else -> NO_SWITCH
                } + " $done")
            }
            // The first sign may come any moment. The second look must be a while after the first.
            if (found == None) phone.change(LOOK_MS) else phone.sleep(LOOK_MS)
        }
    }

    private val allows = keys("Allow notifications|السماح بالإشعارات")

    /**
     * "Allow" makes a press sensitive, but switching off "Allow notifications" allows nothing. So for this one switch, while it is on,
     * its title alone does not count. Every other word of its row does, and so does "allow" on anything else. The callers make sure
     * that the user said it themselves and that the page is about the app they named.
     */
    fun turnsOff(title: String, on: Boolean?) = on == true && title(title) in allows

    /** [names] as the safety check reads them for such a switch. */
    fun withoutAllow(names: List<String>) = names.map { name ->
        name.split(" · ").joinToString(" · ") { if (title(it) in allows) "Notifications" else it }
    }

    private fun refuse(part: WayScreen.Part, s: WayScreen, what: String, off: Boolean = false) {
        if (!part.enabled) throw HandedOver("Opened the page for $what. The control is there but cannot be used now. Nothing was pressed.")
        if (Rules.ask(if (off) withoutAllow(part.names) else part.names, s.texts) != Rules.Ask.NOTHING) throw HandedOver("Opened the page for $what. This one needs the user's confirmation. Nothing was pressed.")
    }

    /** Opens the row [found] on the way. It changes no setting, but it is checked like any other press. False when the switch itself is there now. */
    private suspend fun enter(what: String, app: String, found: Door, done: String, phone: WayPhone, find: (WayScreen) -> Found): Boolean {
        phone.ready()
        val (now, s) = again(found, app, phone, find) ?: run {
            // While the page was still loading, only the row was there. Its own switch is better.
            if (phone.look().let { it.app == app && find(it) is One }) return false
            throw HandedOver("Requested the page for $what. It changed on the way. $done")
        }
        val part = (now as Door).part
        refuse(part, s, what)
        try {
            phone.press(part)
        } catch (e: PromptStop) {
            throw e
        } catch (e: ActionFailed) {
            if (e.message.orEmpty().startsWith("the user")) throw e
            if (e is NotSent) throw HandedOver("Requested the page for $what. A row that leads there changed right before the press. $done")
            throw HandedOver("Requested the page for $what. A row that leads there could not be opened. The setting was not changed.")
        }
        return true
    }

    /**
     * The one touch, and then only the state counts: Android can accept a press from an app like this one and ignore it.
     * [check] gives the proof. Without it nothing is tried again, neither here nor by a model. Only when nothing was sent at all the
     * model may press it. [done]: what was pressed on the way here.
     */
    private suspend fun <T : Any> once(what: String, front: String, phone: WayPhone, done: String, find: (WayScreen) -> Found, touch: suspend () -> Unit, check: suspend () -> T?): T {
        var sent = true
        val failed = try {
            touch()
            false
        } catch (e: PromptStop) {
            throw e
        } catch (e: ActionFailed) {
            if (e.message.orEmpty().startsWith("the user")) throw e
            sent = e !is NotSent
            true
        }
        // Without a press only the user can have changed it meanwhile.
        val end = phone.now() + if (sent) CHANGE_MS else AGAIN_MS
        var asked: Long? = null
        while (true) {
            check()?.let { return it }
            // A question instead of a change will not go away by waiting.
            asked = if (phone.look().asks(front, find)) asked ?: phone.now() else null
            if (phone.now() >= end || asked != null && phone.now() - asked >= STILL_MS) break
            phone.sleep(CHECK_MS)
        }
        val asks = asked != null
        if (!failed && !asks) throw ActionFailed(KEPT)
        if (!sent) throw HandedOver("Opened the page for $what. Its control changed right before the press. $done " +
            if (asks) "Another window is in front now, it may ask something. Leave it to the user." else "Look at the screen. If the setting is still not as asked, you may press it once.")
        throw HandedOver("Opened the page for $what and tried its control once, without proof that it worked. " +
            (if (asks) "Another window is in front now, it may ask something. Answer it only if it asks for exactly this, else leave it to the user. " else "") + "Check the state first and do not repeat the press.")
    }

    /** The control is no longer in the window in front. */
    private fun WayScreen.asks(front: String, find: (WayScreen) -> Found) = app != front || find(this).let { it == None || it == Covered }

    /** [app]: the label of the app whose notifications are meant. */
    suspend fun turn(way: Way, on: Boolean, app: String, sdk: Int, phone: WayPhone): String {
        val what = way.en + if (app.isEmpty()) "" else " of \"${app.take(40)}\""
        phone.ready()
        val state = if (on) "on" else "off"
        // Nothing needs to be opened to see that it is done.
        if (phone.state(way) == on) return receipt(way.key, app, state, already = true)
        val front = open(what, way.pages, sdk, phone)
        val find = { s: WayScreen ->
            find(way, app, s).let { found -> if (found is One && phone.state(way).let { it != null && it != found.on }) Unclear else found }
        }
        val hides = sdk >= HIDES && way.hiddenOn.isNotEmpty()
        var depth = 0
        var first: One? = null
        // What the page behind the last door was called. Only that name says that it is still there: the next page may have a row
        // with one of its other names.
        var behind = emptySet<String>()
        while (first == null) {
            val door = way.doors.getOrNull(depth)
            val done = if (depth == 0) UNTOUCHED else ON_THE_WAY
            val step = { s: WayScreen ->
                if (behind.any { it in s.titles }) None else find(s).let { if (it == None && door != null) door(door, s) else it }
            }
            when (val found = await(what, setOf(front), way.scrolls && !hides, phone, done, step)) {
                is One -> first = found
                is Door -> {
                    val names = phone.look().let { s -> keys(door!!.page).filterTo(HashSet()) { it in s.titles } }
                    if (enter(what, front, found, done, phone, step)) {
                        behind = names
                        depth++
                    }
                }
                else -> {
                    val s = phone.look()
                    if (hides && s.app == front && s.shows(way.hiddenOn) && behind.none { it in s.titles }) throw ActionFailed(KEPT)
                    throw HandedOver("Opened the page for $what. $NO_SWITCH $done")
                }
            }
        }
        val steps = depth + 1
        if (first.on == on) return receipt(way.key, app, state, already = true, returned = phone.back(steps))
        phone.ready()
        val done = if (depth == 0) UNTOUCHED else ON_THE_WAY
        // Time has passed, so this must still be the same switch in the same state.
        val (found, s) = again(first, front, phone, find)
            ?: throw HandedOver("Opened the page for $what. It changed before the press. $done")
        val now = found as One
        val off = way == Way.NOTIFICATIONS && !on && phone.asked && turnsOff(now.press.title, now.press.on) && way.proof(app).all { it in s.titles }
        refuse(now.press, s, what, off)
        var held: Long? = null
        once(what, front, phone, done, find, { if (off) phone.pressOff(now.press) else phone.press(now.press) }) {
            val real = phone.state(way)
            val changed = if (real != null) real == on else {
                val shows = phone.look().let { it.app == front && (find(it) as? One)?.on == on }
                held = if (shows) held ?: phone.now() else null
                held?.let { phone.now() - it >= HOLD_MS } == true
            }
            Unit.takeIf { changed }
        }
        // It is done. Android may still explain what that means, and the user should read it.
        if (way == Way.LOCATION && !on && noticed(front, find, phone)) return receipt(way.key, app, state) + NOTICE
        return receipt(way.key, app, state, returned = phone.back(steps))
    }

    private suspend fun noticed(front: String, find: (WayScreen) -> Found, phone: WayPhone): Boolean {
        val end = phone.now() + NOTICE_MS
        while (true) {
            if (phone.look().asks(front, find)) return true
            if (phone.now() >= end) return false
            phone.sleep(LOOK_MS)
        }
    }

    /** [wanted]: a percentage, "up" or "down". */
    suspend fun brightness(wanted: String, phone: WayPhone): String {
        val what = "the screen brightness"
        phone.ready()
        val page = open(what, listOf(WayPage(Settings.ACTION_DISPLAY_SETTINGS)), 30, phone)
        fun missing() = HandedOver("Opened the page for $what. It has no slider with a known name. The brightness was not changed.")
        var found = await(what, setOf(page), true, phone, find = ::slider) ?: throw missing()
        val inside = found is Door
        if (found is Door) {
            enter(what, page, found, UNTOUCHED, phone, ::slider)
            found = await(what, setOf(page, SYSTEM_UI), false, phone, ON_THE_WAY) { look -> slider(look).takeIf { it is Slider || it == Several } ?: None } ?: throw missing()
            if (found == Unreadable) {
                phone.ready() // the phone may have been locked instead
                throw ActionFailed(KEPT)
            }
        }
        val steps = if (inside) 2 else 1
        val old = (found as Slider).part
        val from = old.level!!
        val to = when (wanted) {
            "up" -> minOf(from + STEP, 100)
            "down" -> maxOf(from - STEP, minOf(from, LOWEST))
            else -> wanted.toInt()
        }
        if (kotlin.math.abs(from - to) <= 1) return receipt(BRIGHTNESS, "", "$from%", already = true, returned = phone.back(steps))
        phone.ready()
        val s = phone.look()
        val now = (slider(s) as? Slider)?.part?.takeIf { it.id == old.id && s.app in setOf(page, SYSTEM_UI) }
            ?: throw HandedOver("Opened the page for $what. It changed before the slider was moved. Nothing was changed.")
        refuse(now, s, what)
        val light = phone.light()
        val got = once(what, s.app, phone, if (inside) ON_THE_WAY else UNTOUCHED, ::slider, { phone.set(now, to) }) {
            // Some sliders only have a few steps. Android's own number must move as well, unless it follows the room.
            (slider(phone.look()) as? Slider)?.part?.level?.takeIf { it != from && kotlin.math.abs(it - to) <= NEAR && (light == null || phone.light() != light) }
        }
        return receipt(BRIGHTNESS, "", "$got%", returned = phone.back(steps))
    }

    private const val STEP = 20
    /** "Darker" never makes the screen unreadable. */
    private const val LOWEST = 5
    private const val NEAR = 10
    /** Android 17 hides some Settings controls from every app that is no accessibility tool. Jusvoq does not claim to be one. */
    const val HIDES = 37
    private const val NOTICE_MS = 600L
    private const val UNTOUCHED = "Nothing was pressed."
    private const val ON_THE_WAY = "Only rows that lead to it were pressed, the setting was not changed."
    private const val NO_SWITCH = "It has no control with a known name."
    /** The end of the request for the phone and for a model: only a finger can do this one. */
    const val KEPT = "Android did not let an app change this. The page is open and only the user can tap it. Do not try again, tell them"

    // ---- what it says ----

    const val BRIGHTNESS = "brightness"
    const val RINGER = "ringer"
    val RINGS = listOf("ring", "vibrate", "silent")
    private const val ALREADY = ", as it already was"
    private const val STAYS = ". Its page is still open"
    private const val NOTICE = ". A notice from Android is open"

    fun receipt(key: String, app: String, state: String, already: Boolean = false, returned: Boolean = true) =
        key + (if (app.isEmpty()) "" else " for \"${app.replace('"', '\'').take(40)}\"") + " is " + state + (if (already) ALREADY else "") + if (returned) "" else STAYS

    private val receipts = Regex("^([a-z_]+)(?: for \"([^\"]*)\")? is (on|off|ring|vibrate|silent|\\d+%)($ALREADY)?(\\Q$STAYS\\E|\\Q$NOTICE\\E)?$")

    val NET = Said("Chat models need internet to answer.", "نماذج الدردشة تحتاج إنترنت عشان ترد.")

    /** True when a chat model may be out of reach after this step. */
    fun offline(receipt: String) = receipt.startsWith("${Way.WIFI.key} is off") || receipt.startsWith("${Way.MOBILE_DATA.key} is off") || receipt.startsWith("${Way.AIRPLANE.key} is on")

    /** One short sentence for a verified receipt, or null when it is none of these. */
    fun said(receipt: String, english: Boolean, net: Boolean = true): String? {
        val (key, app, state, already, stays) = receipts.find(receipt)?.destructured ?: return null
        val way = Way.of(key)
        val main = when {
            key == BRIGHTNESS -> if (english) "Brightness $state." else "السطوع $state."
            key == RINGER -> when (state) {
                "ring" -> if (english) "The phone rings again." else "رجعت الصوت."
                "vibrate" -> if (english) "The phone is on vibrate." else "الجوال على الهزاز."
                else -> if (english) "The phone is on silent." else "الجوال صامت."
            }
            way == null || state != "on" && state != "off" -> return null
            else -> {
                val name = if (english) (if (app.isEmpty()) way.en else "$app notifications") else if (app.isEmpty()) way.ar else "إشعارات $app"
                val be = if (app.isEmpty()) "is" else "are"
                if (english) "$name $be ${if (already.isEmpty()) "" else "already "}$state."
                else if (already.isEmpty()) (if (state == "on") "شغلت " else "طفيت ") + "$name." else "$name ${arabic(way, state == "on")} من قبل."
            }
        }
        val note = if (!net || !offline(receipt)) "" else if (english) " ${NET.en}" else " ${NET.ar}"
        val page = if (stays == NOTICE) (if (english) " There is a notice on the screen." else " وفيه تنبيه مفتوح على الشاشة.") else if (stays.isEmpty()) "" else if (english) " Its settings page is still open." else " وصفحة الإعدادات مفتوحة."
        return main + note + page
    }

    private fun arabic(way: Way, on: Boolean) = when (way) {
        Way.NIGHT_LIGHT, Way.NOTIFICATIONS, Way.MOBILE_DATA -> if (on) "شغالة" else "مطفية"
        else -> if (on) "شغال" else "مطفي"
    }
}
