package app.jusvoq.android

/** Match complete, explicit requests only. Never infer a destination from a fragment. */
internal object QuickRequest {
    private val spaces = Regex("\\s+")
    private val marks = Regex("[\u064B-\u065F\u0640]")
    // Treat direction marks and isolates as boundaries. Never join fragments or accept overrides.
    private val direction = Regex("[\u061C\u200E\u200F\u2066-\u2069]")

    internal fun normalized(text: String) = text.lowercase().replace(direction, " ").trim().trimEnd('!')
        .let { if (it.endsWith("..")) it else it.removeSuffix(".") }
        .replace(marks, "").replace('إ', 'ا').replace('أ', 'ا').replace(spaces, " ").trim()

    data class Clarification(val text: String, val speak: Boolean)

    fun clarification(english: Boolean, quiet: Boolean, silent: Boolean, busy: Boolean): Clarification? {
        if (silent || busy) return null
        val text = if (english) "What would you like me to do?" else "وش تبغاني أسوي؟"
        return Clarification(text, speak = !quiet)
    }

    private val repeats = setOf(
        "again", "one more time", "a little more", "مرة ثانية", "مرة اخرى", "شوي زيادة"
    )

    private val stops = setOf(
        "توقف", "وقف", "وقف التنفيذ", "الغ التنفيذ", "stop", "stop now", "cancel task",
        "اوقف", "وقف خلاص", "خلاص وقف", "لا تكمل"
    )

    // A comma alone can separate words in a transcript. Never accept joined words.
    private const val separator = "(?:[,،] ?| )"
    // A recognizer can split "No. I meant…" across sentences. Only relax the pause detector.
    private const val pauseSeparator = "(?:[.…]+ ?|$separator)"
    private val correction = Regex(
        """(?:^|[ .…,،—-])(?:(?:(?:actually|no)$pauseSeparator)?i meant?|(?:لا$pauseSeparator)?(?:قصدي|اقصد))(?: (?:open|افتح|افتح لي|افتحلي))?$"""
    )
    // A completed replacement needs an explicit correction. "لا أقصد" can also negate a page.
    private val replacement = Regex("""(?:[.,،] ?| )(?:(?:no|actually)${separator}i meant?|لا${separator}قصدي) """)

    /** What was said before a trailing correction cue, empty for a cue alone. Null when there is no cue. */
    private fun beforeCue(text: String): String? {
        // Most recognition updates are unrelated. Avoid scanning them with the full pattern.
        if (!text.endsWith("mean") && !text.endsWith("meant") &&
            !text.endsWith("قصدي") && !text.endsWith("اقصد") &&
            !text.endsWith(" open") && !text.endsWith(" افتح") &&
            !text.endsWith(" افتح لي") && !text.endsWith(" افتحلي")
        ) return null
        val cue = correction.find(text) ?: return null
        return text.take(cue.range.first).trimEnd(' ', '.', '…', ',', '،', '—', '-')
    }

    class Match private constructor(private val key: String, private val apps: AppNames, private val raw: String) {
        private val stem get() = key.trimEnd('.', '…').trimEnd()
        val stop get() = stem in stops
        val unfinished: Boolean get() {
            val text = stem
            // Speech recognizers may omit punctuation even after an explicit correction cue.
            // A recognizer can leave a comma after the cue. Never strip it from an action.
            // Only a standalone cue or a complete shortcut followed by one. Leave prose to the model.
            val original = beforeCue(text.trimEnd(',', '،', ' '))
            if (original != null && (original.isEmpty() || original in repeats || acts(original))) return true
            return (key.endsWith("..") || key.endsWith('…')) && (text in repeats || acts(text))
        }
        private fun acts(text: String) = commandFor(text, apps) != null || ContactRequest.from(text) != null
        val repeat get() = key in repeats
        val command get() = commandFor(key, apps, raw)
        /** A person to call or a chat to open. The contacts are read later, for the final words only. */
        val contact get() = ContactRequest.from(key)
        val question get() = PhoneQuestion.from(key)
        /** A question that trails off or ends in a correction cue. Kept apart from [unfinished], which stops running work. */
        val pausedQuestion get() = PhoneQuestion.paused(key) ||
            beforeCue(stem.trimEnd(',', '،', ' '))?.let(PhoneQuestion::from) != null

        companion object {
            fun from(text: String, apps: AppNames = AppNames.NONE) = Match(normalized(text), apps, text)
        }
    }

    // While a delegated task runs, a sentence that starts like this ends it. The live model decides what comes next.
    private val interruption = Regex(
        """^(?:(?:please |لو سمحت )?(?:stop|cancel|توقف|وقف|اوقف|الغ|الغي|لا تكمل|خلاص وقف)|""" +
            """(?:(?:no|actually|wait|لا|لحظة)$pauseSeparator)?(?:i meant?|قصدي|اقصد))(?=$|[ .…,،!?؟])|""" +
            """^(?:no|لا) ?[,،]|^(?:wait|hold on|لحظة|اصبر|استنى|خلاص)[.…,،]*$"""
    )
    fun interrupts(text: String) = interruption.containsMatchIn(normalized(text))

    fun followUp(text: String) = Match.from(text).repeat
    fun stop(text: String) = Match.from(text).stop
    fun command(text: String, guide: Boolean, apps: AppNames = AppNames.NONE): String? =
        if (guide) null else Match.from(text, apps).command

    private fun commandFor(key: String, apps: AppNames, raw: String = key): String? {
        return when (key) {
            "scroll up", "page up", "مرر لفوق", "مرر للاعلى", "مرر فوق", "اطلع فوق", "اطلع لفوق" -> "scroll up"
            "scroll down", "page down", "مرر لتحت", "مرر للاسفل", "مرر تحت", "انزل تحت", "انزل لتحت" -> "scroll down"
            "go home", "go to home screen", "go to the home screen", "home screen", "افتح الشاشة الرئيسية",
            "ارجع للشاشة الرئيسية", "روح للشاشة الرئيسية", "الشاشة الرئيسية" -> "press home"
            "back", "go back", "ارجع", "رجوع", "ارجع ورا", "ارجع لورا", "ارجع للخلف" -> "press back"
            // A Settings page keeps its name even when an app has the same one.
            else -> direct[polite(key)] ?: settings(key) ?: WayRequest.command(key, apps) ?: app(key, apps) ?: NumberRequest.command(polite(key))
                ?: LinkRequest.command(key, apps, raw)
        }
    }

    internal fun polite(key: String) = key.removePrefix("please ").removePrefix("لو سمحت ")

    /** Whole sentences only. A bare "next", "mute" or "التالي" can mean many things, so the model decides. */
    private val direct: Map<String, String> = buildMap {
        // Speech and keyboards mix these two endings.
        fun on(command: String, words: String) = words.trimIndent().split("|", "\n").map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { put(it, command); put(it.replace('ة', 'ه').replace('ى', 'ي'), command) }
        on("torch on", """turn on the flashlight|turn on flashlight|turn the flashlight on|flashlight on
            turn on the torch|turn on torch|turn the torch on|torch on
            شغل الكشاف|شغل لي الكشاف|شغل كشاف الجوال|افتح الكشاف|ولع الكشاف""")
        on("torch off", """turn off the flashlight|turn off flashlight|turn the flashlight off|flashlight off
            turn off the torch|turn off torch|turn the torch off|torch off
            طف الكشاف|طفي الكشاف|اطفي الكشاف|اطفئ الكشاف|طف كشاف الجوال|سكر الكشاف|قفل الكشاف""")
        on("press volume_up", """volume up|turn up the volume|turn the volume up|raise the volume|increase the volume
            ارفع الصوت|ارفع صوت الجوال|علي الصوت|عل الصوت|زد الصوت|زيد الصوت""")
        on("press volume_down", """volume down|turn down the volume|turn the volume down|lower the volume|decrease the volume
            قصر الصوت|قصر صوت الجوال|نزل الصوت|خفض الصوت|اخفض الصوت|وطي الصوت""")
        on("volume mute", "mute the volume|mute the sound|mute the media|اكتم الصوت|كتم الصوت|اكتم صوت الجوال")
        on("volume unmute", "unmute the volume|unmute the sound|unmute the media|الغ كتم الصوت|الغي كتم الصوت|فك كتم الصوت")
        on("media pause", """pause the music|pause music|pause the song|stop the music|stop the song
            وقف الاغنية|وقف الاغاني|وقف الموسيقى|اوقف الاغنية|اوقف الاغاني|اوقف الموسيقى""")
        on("media play", """play the music|play music|resume the music|resume music|resume the song
            شغل الموسيقى|كمل الموسيقى|كمل الاغنية""")
        on("media next", """next song|next track|play the next song|skip this song|skip the song
            الاغنية التالية|الاغنية اللي بعدها|شغل الاغنية التالية|شغل الاغنية اللي بعدها""")
        on("media previous", """previous song|previous track|play the previous song
            الاغنية السابقة|الاغنية اللي قبلها|شغل الاغنية السابقة|شغل الاغنية اللي قبلها""")
        on("press notifications", """open notifications|open the notifications|open my notifications|show notifications|show my notifications
            افتح الاشعارات|افتح لي الاشعارات|نزل الاشعارات|ورني الاشعارات""")
        on("press recents", """open recent apps|open the recent apps|show recent apps|show the recent apps
            افتح التطبيقات الاخيرة|افتح التطبيقات المفتوحة|ورني التطبيقات المفتوحة""")
    }

    /** The whole rest of the sentence must be one app's name. "افتح واتساب وارسل" is a task for the model. */
    private fun app(key: String, apps: AppNames): String? {
        val request = polite(key)
        val page = openPage(key)
        val names = when {
            page != null -> listOfNotNull(
                page, page.removePrefix("تطبيق "),
                page.takeIf { it.endsWith(" app") }?.removeSuffix(" app")?.removePrefix("the "),
            )
            request.startsWith("شغل تطبيق ") -> listOf(request.removePrefix("شغل تطبيق "))
            else -> return null
        }
        // The package is exact. A label could match another app if this one was removed meanwhile.
        return names.distinct().mapNotNull(apps::find).distinct().singleOrNull()?.let { "open \"$it\"" }
    }

    // Accept only a complete open request followed by a known system page.
    // Never strip qualifiers from other commands or run a prefix of a longer task.
    private fun openPage(key: String): String? {
        val request = polite(key)
        return when {
            request.startsWith("open ") -> request.removePrefix("open ").removeSuffix(" please")
            request.startsWith("افتح ") -> request.removePrefix("افتح ").removePrefix("لي ")
            request.startsWith("افتحلي ") -> request.removePrefix("افتحلي ")
            else -> return null
        }
    }

    private fun settings(key: String): String? {
        val page = openPage(key) ?: return null
        settingFor(page)?.let { return it }
        // Both sides must be exact page names. Do not recursively interpret a second correction.
        if (page.length > 128) return null
        val cue = replacement.find(page) ?: return null
        val original = settingFor(page.take(cue.range.first)) ?: return null
        val tail = page.substring(cue.range.last + 1)
        val revised = settingFor(openPage(tail) ?: tail) ?: return null
        if (original == "settings home" || revised == "settings home" || original == revised) return null
        return revised
    }

    private fun settingFor(page: String): String? {
        return when (page) {
            "settings", "الاعدادات", "اعدادات الجوال" -> "settings home"
            "about phone", "about phone settings", "حول الهاتف", "اعدادات حول الهاتف" -> "settings about"
            "apps settings", "installed apps settings", "اعدادات التطبيقات" -> "settings apps"
            "language settings", "system language settings", "اعدادات اللغة", "اعدادات لغة النظام" -> "settings language"
            "bluetooth settings", "اعدادات bluetooth", "اعدادات البلوتوث", "اعدادات بلوتوث" -> "settings bluetooth"
            "display settings", "اعدادات الشاشة" -> "settings display"
            "battery settings", "اعدادات البطارية" -> "settings battery"
            "battery saver settings", "اعدادات توفير الطاقة", "اعدادات توفير البطارية" -> "settings battery_saver"
            "notification settings", "notifications settings", "اعدادات الاشعارات", "اعدادات اشعارات" -> "settings notifications"
            "sound settings", "اعدادات الصوت" -> "settings sound"
            "wifi settings", "wi‑fi settings", "wi-fi settings", "wi fi settings",
            "اعدادات wifi", "اعدادات wi-fi", "اعدادات wi‑fi", "اعدادات wi fi",
            "اعدادات الواي فاي", "اعدادات الوايفاي", "اعدادات واي فاي", "اعدادات وايفاي" -> "settings wifi"
            "accessibility settings", "اعدادات امكانية الوصول" -> "settings accessibility"
            "storage settings", "phone storage settings", "اعدادات التخزين", "اعدادات مساحة التخزين" -> "settings storage"
            "date and time settings", "date & time settings", "اعدادات التاريخ والوقت", "اعدادات الوقت والتاريخ" ->
                "settings date_time"
            "location settings", "اعدادات الموقع", "اعدادات الموقع الجغرافي" -> "settings location"
            "default apps settings", "default app settings", "اعدادات التطبيقات الافتراضية" -> "settings default_apps"
            "network settings", "network & internet settings", "network and internet settings",
            "اعدادات الشبكة", "اعدادات الشبكة والانترنت" -> "settings network"
            "on-screen keyboard settings", "on‑screen keyboard settings",
            "onscreen keyboard settings", "on screen keyboard settings",
            "اعدادات لوحة المفاتيح على الشاشة", "اعدادات لوحة المفاتيح الظاهرية" -> "settings keyboard"
            "alarms", "my alarms", "the alarms", "المنبهات", "المنبه" -> "settings alarms"
            "timers", "my timers", "the timers", "المؤقتات", "المؤقت", "الموقتات", "الموقت" -> "settings timers"
            "data usage", "data usage settings", "mobile data usage", "استخدام البيانات", "استهلاك البيانات", "استهلاك النت",
            "اعدادات استخدام البيانات" -> "settings data_usage"
            "vpn settings", "اعدادات vpn", "اعدادات في بي ان" -> "settings vpn"
            "cast settings", "screen cast settings", "اعدادات البث", "اعدادات بث الشاشة", "اعدادات ارسال الشاشة" -> "settings cast"
            else -> null
        }
    }
}
