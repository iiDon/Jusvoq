package app.jusvoq.android

import android.annotation.SuppressLint
import android.provider.Settings

/** One documented page. [since]: the first Android version that has it. */
internal class WayPage(val action: String, val since: Int = 30, val forApp: Boolean = false)

/**
 * A setting people change often: its documented Settings pages, the best first, and the exact titles its one switch can have.
 * [stock]: from Android's own Settings strings, 11 to 16, in English and Arabic. [maker]: what phone makers write. Those are not
 * verified on a device. A wrong title only means that the model takes over, because nothing else is ever pressed.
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
    /** From this Android version the page hides its switch from apps like this one, although a finger can press it. */
    val hiddenSince: Int = Int.MAX_VALUE,
) {
    // https://developer.android.com/reference/android/provider/Settings.Panel#ACTION_WIFI
    // https://developer.android.com/reference/android/provider/Settings#ACTION_WIFI_SETTINGS
    WIFI("Wi-Fi", "الواي فاي", listOf(WayPage(Settings.Panel.ACTION_WIFI), WayPage(Settings.ACTION_WIFI_SETTINGS)),
        "Wi-Fi|Use Wi-Fi|استخدام Wi-Fi", "WLAN|Use WLAN|واي فاي|الواي فاي|شبكة Wi-Fi"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_BLUETOOTH_SETTINGS
    BLUETOOTH("Bluetooth", "البلوتوث", listOf(WayPage(Settings.ACTION_BLUETOOTH_SETTINGS)),
        "Bluetooth|Use Bluetooth|بلوتوث|استخدام البلوتوث", "البلوتوث"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_DISPLAY_SETTINGS
    DARK_MODE("Dark mode", "الوضع الداكن", listOf(WayPage(Settings.ACTION_DISPLAY_SETTINGS)),
        "Dark theme|Use Dark theme|المظهر الداكن|استخدام المظهر الداكن", "Dark mode|الوضع الداكن", choices = "Dark|داكن" to "Light|فاتح", scrolls = true),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_ZEN_MODE_PRIORITY_SETTINGS
    DND("Do Not Disturb", "عدم الإزعاج", listOf(WayPage(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)),
        "Do Not Disturb|وضع عدم الإزعاج", "Use Do Not Disturb|عدم الإزعاج", buttons = "Turn on now|التفعيل الآن" to "Turn off now|الإيقاف الآن"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_BATTERY_SAVER_SETTINGS
    BATTERY_SAVER("Battery saver", "توفير البطارية", listOf(WayPage(Settings.ACTION_BATTERY_SAVER_SETTINGS)),
        "Use Battery Saver|استخدام ميزة توفير شحن البطارية|استخدام الوضع توفير شحن البطارية",
        "Battery Saver|توفير شحن البطارية|Power saving|Power saving mode|توفير الطاقة|وضع توفير الطاقة"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_AIRPLANE_MODE_SETTINGS
    AIRPLANE("Airplane mode", "وضع الطيران", listOf(WayPage(Settings.ACTION_AIRPLANE_MODE_SETTINGS)),
        "Airplane mode|وضع الطيران|وضع الطائرة", "Aeroplane mode|Flight mode|نمط الطيران", scrolls = true, hiddenSince = 37),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_AUTO_ROTATE_SETTINGS
    AUTO_ROTATE("Auto-rotate", "التدوير التلقائي", listOf(WayPage(Settings.ACTION_AUTO_ROTATE_SETTINGS, since = 31), WayPage(Settings.ACTION_DISPLAY_SETTINGS)),
        "Use auto-rotate|Auto-rotate screen|استخدام التدوير التلقائي|التدوير التلقائي للشاشة", "Auto-rotate|Auto rotate|التدوير التلقائي", scrolls = true),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_NIGHT_DISPLAY_SETTINGS
    NIGHT_LIGHT("Night light", "الإضاءة الليلية", listOf(WayPage(Settings.ACTION_NIGHT_DISPLAY_SETTINGS)),
        "Use Night Light|استخدام ميزة الإضاءة الليلية", "Night Light|الإضاءة الليلية|Eye comfort shield|واقي راحة العين",
        buttons = "Turn on now|التفعيل الآن" to "Turn off now|الإيقاف الآن"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_LOCATION_SOURCE_SETTINGS
    LOCATION("Location", "الموقع", listOf(WayPage(Settings.ACTION_LOCATION_SOURCE_SETTINGS)),
        "Use location|استخدام الموقع الجغرافي", "Location|Location services|الموقع|الموقع الجغرافي"),
    // https://developer.android.com/reference/android/provider/Settings#ACTION_APP_NOTIFICATION_SETTINGS
    NOTIFICATIONS("Notifications", "الإشعارات", listOf(WayPage(Settings.ACTION_APP_NOTIFICATION_SETTINGS, forApp = true)),
        "All %s notifications|جميع إشعارات %s", "Allow notifications|Show notifications|السماح بالإشعارات|عرض الإشعارات");

    val key = name.lowercase()
    private val all = Ways.keys(stock) + Ways.keys(maker)

    /** The titles that count for [app], the label of the one app meant. */
    fun titles(app: String) = if (this == NOTIFICATIONS) all.map { it.replace("%s", Ways.title(app)) }.toSet() else all

    /** What the page must show when the title of a control says too little. For an app's notifications that is the app. */
    fun proof(app: String) = if (this == NOTIFICATIONS) setOf(Ways.title(app)) else all

    companion object {
        fun of(key: String) = entries.find { it.key == key }
    }
}

/** One look at the screen, without Android types. [app]: the package in front, empty when nothing can be read. */
internal class WayScreen(val app: String, val parts: List<Part>, words: List<String> = emptyList(), val texts: String = "") {
    /**
     * [on]: the state of a switch, null for anything else. [level]: a slider in percent. [front]: in the window that has the
     * focus, so no dialog lies over it. [names]: everything that can make it sensitive.
     */
    data class Part(val id: Int, val title: String, val on: Boolean? = null, val level: Int? = null, val pressable: Boolean = true,
        val enabled: Boolean = true, val front: Boolean = true, val names: List<String> = listOf(title))

    val titles = (parts.map { it.title } + words).mapTo(HashSet(), Ways::title)
}

/** The phone's side of a way. Every function may throw [ActionFailed]. */
internal interface WayPhone {
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** Waits while the user is still talking. Throws when they corrected or stopped the request, or the phone was locked. */
    suspend fun ready()
    /** Requests the page and returns the app that shows it. Null when this phone has no such page, and then nothing happened. */
    suspend fun open(page: WayPage): String?
    suspend fun look(): WayScreen
    /** The state as Android itself reports it to every app, or null when it does not. */
    fun state(way: Way): Boolean?
    /** Android's own number for the brightness, or null when it changes by itself. */
    fun light(): Int?
    suspend fun press(part: WayScreen.Part)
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
    /** A row that leads to the slider. */
    private data class Door(val part: WayScreen.Part) : Found
    private data object None : Found
    private data object Several : Found
    /** It is there, but under another window. */
    private data object Covered : Found
    /** The page shows another state than Android reports. */
    private data object Unclear : Found

    private fun Found.same(o: Found) = when (this) {
        is One -> o is One && on == o.on && press.id == o.press.id
        is Slider -> o is Slider && part.id == o.part.id && part.level == o.part.level
        is Door -> o is Door && part.id == o.part.id
        else -> false
    }

    private val states = Ways.keys("On|Off|مفعّل|غير مفعّل|تشغيل|إيقاف|قيد التشغيل|قيد الإيقاف")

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
        if (!here) return None
        way.buttons?.let { (on, off) ->
            val a = among(on).filter { it.on == null }
            val b = among(off).filter { it.on == null }
            if (a.size + b.size > 1) return Several
            (a + b).singleOrNull()?.let { return One(a.isEmpty(), it) }
        }
        // Some makers write only "On" or "Off" on the switch, under the name of the page.
        return parts.filter { it.on != null && title(it.title) in states }.singleOrNull()?.let { One(it.on!!, it) } ?: None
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
    private suspend fun await(what: String, apps: Set<String>, scrolls: Boolean, phone: WayPhone, find: (WayScreen) -> Found): Found? {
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
                if (still && found == None) return null
                throw HandedOver("Requested the page for $what. " + when {
                    !here -> "Another app or an unreadable window is in front."
                    found == Several -> "Several controls have that name."
                    found == Covered -> "Another window is in front of its control."
                    found == Unclear -> "The page shows another state than Android reports."
                    else -> NO_SWITCH
                } + " Nothing was pressed.")
            }
            phone.sleep(LOOK_MS)
        }
    }

    private fun refuse(part: WayScreen.Part, s: WayScreen, what: String) {
        if (!part.enabled) throw HandedOver("Opened the page for $what. The control is there but cannot be used now. Nothing was pressed.")
        if (Rules.ask(part.names, s.texts) != Rules.Ask.NOTHING) throw HandedOver("Opened the page for $what. This one needs the user's confirmation. Nothing was pressed.")
    }

    /**
     * The one touch, and then only the state counts: Android can accept a press from an app like this one and ignore it.
     * [check] gives the proof. Without it nothing is tried again, neither here nor by a model.
     */
    private suspend fun <T : Any> once(what: String, front: String, phone: WayPhone, covered: (WayScreen) -> Boolean, touch: suspend () -> Unit, check: suspend () -> T?): T {
        val failed = try {
            touch()
            false
        } catch (e: PromptStop) {
            throw e
        } catch (e: ActionFailed) {
            if (e.message.orEmpty().startsWith("the user")) throw e
            true
        }
        val end = phone.now() + CHANGE_MS
        while (true) {
            check()?.let { return it }
            if (phone.now() >= end) break
            phone.sleep(LOOK_MS)
        }
        val s = phone.look()
        val asks = s.app != front || covered(s)
        if (!failed && !asks) throw ActionFailed(KEPT)
        throw HandedOver("Opened the page for $what and tried its control once, without proof that it worked. " +
            (if (asks) "Another window is in front now, it may ask something. " else "") + "Check the state first and do not repeat the press.")
    }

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
        val first = await(what, setOf(front), way.scrolls, phone, find) as One?
            ?: throw if (sdk >= way.hiddenSince) ActionFailed(KEPT) else HandedOver("Opened the page for $what. $NO_SWITCH Nothing was pressed.")
        if (first.on == on) return receipt(way.key, app, state, already = true, returned = phone.back(1))
        phone.ready()
        // Time has passed, so this must still be the same switch in the same state.
        val s = phone.look()
        val now = (if (s.app == front) find(s) else None) as? One
        if (now == null || !now.same(first)) throw HandedOver("Opened the page for $what. It changed before the press. Nothing was pressed.")
        refuse(now.press, s, what)
        once(what, front, phone, { find(it) == Covered }, { phone.press(now.press) }) {
            val real = phone.state(way)
            val done = if (real != null) real == on else phone.look().let { it.app == front && (find(it) as? One)?.on == on }
            Unit.takeIf { done }
        }
        return receipt(way.key, app, state, returned = phone.back(1))
    }

    /** [wanted]: a percentage, "up" or "down". */
    suspend fun brightness(wanted: String, phone: WayPhone): String {
        val what = "the screen brightness"
        phone.ready()
        val page = open(what, listOf(WayPage(Settings.ACTION_DISPLAY_SETTINGS)), 30, phone)
        fun missing() = HandedOver("Opened the page for $what. It has no slider with a known name. Nothing was changed.")
        var found = await(what, setOf(page), true, phone, ::slider) ?: throw missing()
        val inside = found is Door
        if (found is Door) {
            val door = found.part
            phone.ready()
            val s = phone.look()
            if (s.app != page || !found.same(slider(s))) throw missing()
            refuse(door, s, what)
            phone.press(door)
            found = await(what, setOf(page, SYSTEM_UI), false, phone) { look -> slider(look).takeIf { it is Slider || it == Several } ?: None } ?: throw missing()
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
        val got = once(what, s.app, phone, { slider(it) == Covered }, { phone.set(now, to) }) {
            // Some sliders only have a few steps. Android's own number must move as well, unless it follows the room.
            (slider(phone.look()) as? Slider)?.part?.level?.takeIf { it != from && kotlin.math.abs(it - to) <= NEAR && (light == null || phone.light() != light) }
        }
        return receipt(BRIGHTNESS, "", "$got%", returned = phone.back(steps))
    }

    private const val STEP = 20
    /** "Darker" never makes the screen unreadable. */
    private const val LOWEST = 5
    private const val NEAR = 10
    private const val NO_SWITCH = "It has no control with a known name."
    /** The end of the request for the phone and for a model: only a finger can do this one. */
    const val KEPT = "Android did not let an app change this. The page is open and only the user can tap it. Do not try again, tell them"

    // ---- what it says ----

    const val BRIGHTNESS = "brightness"
    const val RINGER = "ringer"
    val RINGS = listOf("ring", "vibrate", "silent")
    private const val ALREADY = ", as it already was"
    private const val STAYS = ". Its page is still open"

    fun receipt(key: String, app: String, state: String, already: Boolean = false, returned: Boolean = true) =
        key + (if (app.isEmpty()) "" else " for \"${app.replace('"', '\'').take(40)}\"") + " is " + state + (if (already) ALREADY else "") + if (returned) "" else STAYS

    private val receipts = Regex("^([a-z_]+)(?: for \"([^\"]*)\")? is (on|off|ring|vibrate|silent|\\d+%)($ALREADY)?(\\Q$STAYS\\E)?$")

    /** True when a chat model may be out of reach after this step. */
    fun offline(receipt: String) = receipt.startsWith("${Way.WIFI.key} is off") || receipt.startsWith("${Way.AIRPLANE.key} is on")

    /** One short sentence for a verified receipt, or null when it is none of these. */
    fun said(receipt: String, english: Boolean): String? {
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
        val net = if (!offline(receipt)) "" else if (english) " Chat models need internet to answer." else " نماذج الدردشة تحتاج إنترنت عشان ترد."
        val page = if (stays.isEmpty()) "" else if (english) " Its settings page is still open." else " وصفحة الإعدادات مفتوحة."
        return main + net + page
    }

    private fun arabic(way: Way, on: Boolean) = when (way) {
        Way.NIGHT_LIGHT, Way.NOTIFICATIONS -> if (on) "شغالة" else "مطفية"
        else -> if (on) "شغال" else "مطفي"
    }
}
