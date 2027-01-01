package app.jusvoq.android

/**
 * "طف الواي فاي", "turn on dark mode", "حط الجوال هزاز" and "brightness 40%" as the whole sentence. A condition, a time, a second
 * task, a question or any unknown word gives null, and the model decides.
 */
internal object WayRequest {
    // Folded spellings, see [NumberRequest.fold]: no hyphens, and one form of each Arabic letter that keyboards mix.
    private const val DARK = "(?:ال)?(?:وضع|مظهر|ثيم) (?:ال)?(?:داكن|مظلم|غامق|ليلي)|dark (?:mode|theme)"
    private const val LIGHT = "(?:ال)?(?:وضع|مظهر|ثيم) (?:ال)?(?:فاتح|نهاري)|light (?:mode|theme)"
    private val names = listOf(
        // The Arabic recognizer often loses the "فاي".
        Way.WIFI to "(?:ال)?واي ?فاي|الواي|wi ?fi",
        Way.BLUETOOTH to "(?:ال)?بلوتوث|bluetooth",
        Way.MOBILE_DATA to "بيانات (?:ال)?(?:جوال|هاتف(?: (?:ال)?محمول)?|محمول|شريحه)|(?:ال)?بيانات (?:ال)?خلويه|(?:ال)?داتا|(?:mobile|cellular) data",
        Way.DARK_MODE to DARK,
        Way.DND to "(?:وضع |ميزه )?عدم (?:ال)?ازعاج|do not disturb(?: mode)?|dnd",
        Way.BATTERY_SAVER to "(?:وضع |ميزه )?توفير (?:شحن )?(?:ال)?(?:طاقه|بطاريه)|battery saver(?: mode)?|power sav(?:er|ing)(?: mode)?|low power mode",
        Way.AIRPLANE to "(?:وضع|نمط) (?:ال)?(?:طيران|طايره)|(?:airplane|aeroplane|flight) mode",
        Way.AUTO_ROTATE to "(?:ال)?تدوير (?:ال)?تلقايي(?: للشاشه)?|(?:ال)?تدوير الشاشه(?: تلقاييا)?|(?:ال)?دوران (?:ال)?(?:شاشه|تلقايي)|auto ?rotat(?:e|ion)|screen rotation",
        Way.NIGHT_LIGHT to "(?:ال)?اضاءه (?:ال)?ليليه|(?:ال)?ضوء (?:ال)?ليلي|night light|" +
            // Samsung's names, old and new, and what people say for them.
            "(?:ال)?(?:درع|واقي) ل?(?:ال)?راحه (?:ال)?(?:عين|عينين|عيون)|(?:وضع |ميزه )?(?:ال)?(?:راحه|حمايه) (?:ال)?(?:عين|عينين|عيون)|" +
            "(?:ال)?فلتر (?:ال)?ضوء (?:ال)?ازرق|eye comfort(?: shield| mode)?|blue light filter",
        // "افتح الموقع" and "سكر الموقع" can mean a website.
        Way.LOCATION to "(?:ال)?موقع (?:ال)?جغرافي|خدم(?:ه|ات) (?:ال)?موقع|موقع الجوال|gps|(?:my )?location(?: services?)?",
    ).map { (way, pattern) -> way to Regex(pattern) }
    private val place = Regex("(?:ال)?موقع")
    /** "الغ البيانات" could mean to delete them. */
    private const val DATA = "البيانات"

    /** "افتح الواي فاي" can mean its page or its switch, so it is not here. */
    private const val ON_AR = "شغلي?|فعلي?"
    private const val OFF_AR = "طفي?|اطفي|شيل|افصل|اقفلي?|قفلي?|سكري?|اغلقي?|اوقفي?|وقفي?|عطلي?|الغي?"
    private val arabic = Regex("(?:($ON_AR)|$OFF_AR)(?: لي)? (?:ال )?(.+)")
    private val english = listOf(
        Regex("(?:turn|switch) (on|off) (?:the |my )?(.+)"), Regex("(enable|disable|activate|deactivate) (?:the |my )?(.+)"),
        Regex("(?:(?:turn|switch) )?(?:the |my )?(.+) (on|off)"), Regex("(kill) (?:the |my )?(.+)"),
    )
    /** "حط الجوال على وضع الطيران": only what is a state of the whole phone. */
    private val states = setOf(Way.AIRPLANE, Way.DND, Way.DARK_MODE, Way.BATTERY_SAVER)
    /** "ابي البلوتوث يشتغل", "خل الواي فاي شغال". */
    private val wished = Regex("(?:ابي|ابغي|ابغا|خل) (.+) (?:(يشتغل|تشتغل|شغال|شغاله)|طافي|مطفي|مقفل|يطفي|يتقفل)")
    private val starts = setOf("on", "enable", "activate")

    // Here the spelling stays as it was said, for the name of the app.
    private const val PROGRAM = "(?:(?:تطبيق|برنامج) )?"
    private const val NEWS = "(?:ال)?(?:اشعارات|تنبيهات)"
    private val muteApp = listOf(
        // "افتح اشعارات واتساب" may only want to read them.
        Regex("(?:(شغلي?|فعلي?|رجعي?)|طفي?|اطفي?ئ?|اقفلي?|قفلي?|سكري?|اغلقي?|اوقفي?|وقفي?|عطلي?|الغي?)(?: لي)? $NEWS $PROGRAM(.+)"),
        Regex("(?:(?:turn|switch) (?:(on)|off)|(enable)|disable) (?:the |my )?notifications (?:for|from|of|on|in) (?:the )?(.+?)(?: app)?"),
        Regex("(?:(?:turn|switch) (?:(on)|off)|(enable)|disable) (?:the |my )?(.+?) notifications"),
    )
    private val appPages = listOf(
        "app_info" to "(?:معلومات $PROGRAM|app info (?:for|of) (?:the )?)(.+)",
        "app_info" to "(?:the )?(.+?) app info",
        "app_notifications" to "(?:اعدادات $NEWS $PROGRAM|notification settings (?:for|of) (?:the )?)(.+)",
        "app_notifications" to "(?:the )?(.+?) notification settings",
        "app_language" to "(?:لغ[ةه] $PROGRAM|app language (?:for|of) (?:the )?)(.+)",
        "app_language" to "(?:the )?(.+?) app language",
    ).map { (page, pattern) -> page to Regex(pattern) }

    private const val PUT_AR = "(?:حطي?|خلي?|حولي?|اجعل|ضع)"
    private const val PHONE_AR = "(?:ال)?(?:جوال|جوالي|هاتف|هاتفي|تلفون|تليفون)"
    private const val PUT_EN = "(?:put|set|switch|turn|change|make) (?:(?:my|the) )?(?:phone|ringer)(?: (?:on|to|in|into))?"
    private val into = Regex("$PUT_AR (?:$PHONE_AR|الشاشه) (?:(?:علي|في) |ل(?=ل))?(.+)|(?:put|set|switch|turn) (?:my|the) phone (?:in|on|to|into) (.+)|switch to (.+)")
    private fun mode(ar: String, en: String) = Regex("(?:ال|وضع (?:ال)?)?$ar|$PUT_AR (?:$PHONE_AR|ه)(?: علي)? (?:ال)?(?:وضع (?:ال)?)?$ar|(?:حط|خل|حول)ي?ه(?: علي)? (?:ال)?$ar|" +
        "(?:شغلي?|فعلي?) (?:ال)?(?:وضع (?:ال)?)?$ar|(?:الوضع|وضع) (?:ال)?$ar|$en(?: mode)?|$PUT_EN $en(?: mode)?|(?:turn|switch) on (?:the )?$en(?: mode)?")
    private val silent = mode("(?:صامت|سايلنت|سايلانت)", "silent")
    private val vibrate = mode("هزاز", "vibrat(?:e|ion)")
    private val rings = Regex("(?:رجع|ارجع) (?:ال)?صوت(?: $PHONE_AR)?|(?:$OFF_AR|شيلي?) (?:ال)?(?:وضع (?:ال)?)?(?:صامت|سايلنت|هزاز)|" +
        "(?:شيلي?|طلعي?|اطلع) $PHONE_AR من (?:ال)?(?:وضع (?:ال)?)?(?:صامت|سايلنت|هزاز)|$PUT_AR $PHONE_AR(?: علي)? (?:ال)?(?:وضع (?:ال)?)?(?:رنين|عام)|" +
        "(?:turn|switch) off (?:the )?(?:silent|vibrate)(?: mode)?|(?:turn|switch) (?:silent|vibrate)(?: mode)? off|" +
        "$PUT_EN (?:ring|normal|loud)(?: mode)?|unsilence (?:my|the) phone|take (?:my|the) phone off (?:silent|vibrate)")

    private const val SCREEN_AR = "(?:ال)?(?:سطوع(?: الشاشه| الجوال)?|(?:اضاءه|نور) (?:الشاشه|الجوال))"
    private const val SCREEN_EN = "(?:(?:the|my) )?(?:(?:screen|display|phone) )?brightness"
    private val brighter = Regex("(?:ارفعي?|زيدي?|زد|علي|عل|قوي?) $SCREEN_AR(?: شوي)?|$SCREEN_EN up|(?:turn up|increase|raise) $SCREEN_EN|" +
        "turn $SCREEN_EN up|(?:make (?:the |my )?screen|screen) brighter")
    private val dimmer = Regex("(?:نزلي?|قصري?|خففي?|خفضي?|اخفضي?|قللي?|وطي|وط) $SCREEN_AR(?: شوي)?|$SCREEN_EN down|(?:turn down|decrease|lower|reduce) $SCREEN_EN|" +
        "turn $SCREEN_EN down|dim (?:the |my )?screen|make (?:the |my )?screen dimmer")
    private val exactly = listOf(
        // "ارفع السطوع عشرين بالميه" may mean by so much.
        Regex("(?:(?:حطي?|خلي?|اضبطي?|اجعل|ضع|ابي|ابغي) )?$SCREEN_AR (?:(?:علي|الي|عند|ع|ل) )?(.+)"),
        Regex("(?:ارفع|عل|زد|نزل|قصر|خفف|اخفض|قلل) $SCREEN_AR (?:(?:علي|الي) |ل ?(?!ل)(?=.)|(?=كامل|للاخر|عالاخر|للنص))(.+)"),
        Regex("(?:(?:set|turn|put|change) )?$SCREEN_EN (?:(?:up |down )?(?:to|at) )?(.+)"), Regex("(?:raise|lower|increase|decrease|reduce) $SCREEN_EN to (.+)"),
        Regex("()(?:full|max|maximum) brightness"),
    )

    /** [key] is already normalized by [QuickRequest] and plain, see [PlainRequest]. */
    fun command(key: String, apps: AppNames): String? {
        if (key.length > 96) return null
        val text = NumberRequest.fold(key)
        ringer(text)?.let { return "switch ${Ways.RINGER} $it" }
        brightness(text)?.let { return "switch ${Ways.BRIGHTNESS} $it" }
        if (text.matches(Regex("(?:$ON_AR) (?:$LIGHT)|(?:turn|switch) on (?:$LIGHT)|(?:$LIGHT) on"))) return "switch ${Way.DARK_MODE.key} off"
        plain(text)?.let { (way, on) -> return "switch ${way.key} ${if (on) "on" else "off"}" }
        return ofApp(key, apps)
    }

    private fun plain(text: String): Pair<Way, Boolean>? {
        fun way(name: String) = names.find { it.second.matches(name) }?.first
        into.matchEntire(text)?.let { found -> found.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.let { if (it.startsWith("ل") && way(it) == null) "ا$it" else it }?.let(::way)?.takeIf { it in states }?.let { return it to true } }
        wished.matchEntire(text)?.let { found -> way(found.groupValues[1])?.let { return it to found.groupValues[2].isNotEmpty() } }
        // "رجع بيانات الجوال" may mean a backup.
        if (text.startsWith("رجع ")) way(text.removePrefix("رجع "))?.takeIf { it != Way.MOBILE_DATA }?.let { return it to true }
        arabic.matchEntire(text)?.let { found ->
            val on = found.groupValues[1].isNotEmpty()
            val name = found.groupValues[2]
            if (place.matches(name) && Regex("(?:شغل|فعل|طف|اطفي|عطل).*").matches(text)) return Way.LOCATION to on
            if (name == DATA && Regex("(?:شغل|فعل|طف|اطفي|عطل|اقفل|قفل|سكر|وقف|اوقف).*").matches(text)) return Way.MOBILE_DATA to on
            return way(name)?.let { it to on }
        }
        for ((i, form) in english.withIndex()) {
            val (a, b) = form.matchEntire(text)?.destructured ?: continue
            val (state, name) = if (i == 2) b to a else a to b
            way(name)?.let { return it to (state in starts) }
        }
        return null
    }

    private fun ofApp(key: String, apps: AppNames): String? {
        fun find(name: String) = apps.find(name.trim()) ?: apps.find(name.trim().removePrefix("تطبيق "))
        for (form in muteApp) {
            val found = form.matchEntire(key)?.groupValues ?: continue
            val app = find(found.last()) ?: continue
            return "switch ${Way.NOTIFICATIONS.key} \"$app\" ${if (found.subList(1, found.size - 1).any { it.isNotEmpty() }) "on" else "off"}"
        }
        val page = Regex("(?:open|show|show me|افتحي?|افتحلي|ورني|وريني)(?: لي)? (.+)").matchEntire(key)?.groupValues?.get(1) ?: return null
        for ((name, form) in appPages) form.matchEntire(page)?.groupValues?.get(1)?.let(::find)?.let { return "settings $name \"$it\"" }
        return null
    }

    private fun ringer(text: String) = when {
        silent.matches(text) -> "silent"
        vibrate.matches(text) -> "vibrate"
        rings.matches(text) -> "ring"
        else -> null
    }

    private fun brightness(text: String): String? {
        if (brighter.matches(text)) return "up"
        if (dimmer.matches(text)) return "down"
        for (form in exactly) form.matchEntire(text)?.groupValues?.get(1)?.let { return if (it.isEmpty()) "100" else NumberRequest.percent(it)?.toString() }
        return null
    }
}
