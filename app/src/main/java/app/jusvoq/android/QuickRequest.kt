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
        val stop get() = stem in stops || PlainRequest.of(stem) in stops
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
        val repeat get() = key in repeats || PlainRequest.of(key) in repeats
        val command get() = commandFor(key, apps, raw)
        val plays get() = command?.startsWith("search ") == true && LinkRequest.plays(key)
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

    /** "شوي" only makes sense for these, and they move by one step anyway. */
    private val steps = setOf("press volume_up", "press volume_down", "scroll up", "scroll down", "switch brightness up", "switch brightness down")
    private val amount = Regex(" (?:شوي|شويه|شويتين|قليلا|كمان|a bit|a little|a little bit|a notch|some|more|a bit more|a little more)$")

    /** Several [JoinedRequest.lines] when the sentence holds several complete requests. */
    private fun commandFor(said: String, apps: AppNames, raw: String = said): String? =
        single(said, apps) ?: LinkRequest.command(said, apps, raw) ?: joined(said, apps)?.command

    private fun joined(key: String, apps: AppNames) = JoinedRequest.of(key) { single(it, apps) }

    /** What [text] asked for, part by part. Null when it holds no request that another can be added to. */
    fun parts(text: String, apps: AppNames): JoinedRequest.Joined? = normalized(text).let { key ->
        single(key, apps)?.let { JoinedRequest.one(key, it) } ?: joined(key, apps)
    }

    /** See [JoinedRequest.more]. */
    fun more(text: String, before: JoinedRequest.Joined, apps: AppNames) = JoinedRequest.more(normalized(text), before) { single(it, apps) }

    /** One complete request without words of the user's own. */
    private fun single(said: String, apps: AppNames): String? {
        val key = PlainRequest.of(said)
        val text = NumberRequest.fold(key)
        // A Settings page keeps its name even when an app has the same one.
        (direct(text) ?: settings(key) ?: WayRequest.command(key, apps) ?: app(key, apps) ?: NumberRequest.command(key))?.let { return it }
        val less = text.replace(amount, "")
        if (less != text) (direct(less) ?: WayRequest.command(less, apps))?.takeIf { it in steps }?.let { return it }
        return null
    }

    internal fun polite(key: String) = key.removePrefix("please ").removePrefix("لو سمحت ")

    private const val LIGHT_AR = "(?:(?:ال)?(?:كشاف|فلاش)(?: الجوال| جوالي)?|لمبه (?:الجوال|جوالي))"
    private const val LIGHT_EN = "(?:the |my )?(?:(?:phone )?flash ?light|torch)"
    private const val SOUND_AR = "(?:الصوت|صوت (?:الجوال|جوالي|الوسايط))"
    private const val SOUND_EN = "(?:the |my )?(?:(?:media|phone) )?volume"
    private const val CLOSE_AR = "(?:طف|اقفل|سكر|اغلق|وقف)"
    private const val NEXT_AR = "(?:التاليه|الجايه|اللي بعد(?:ها)?)"
    private const val LAST_AR = "(?:السابقه|اللي قبل(?:ها)?|اللي فاتت)"
    private const val TRACK = "(?:song|track)"

    /**
     * Whole sentences only, in the spelling of [NumberRequest.fold] and after [PlainRequest]. A bare "next", "mute" or "التالي" can mean
     * many things, so the model decides. So does "it": it may be something on the screen.
     */
    private val direct = listOf(
        "torch on" to "(?:شغل|فعل|افتح|ولع|نور) $LIGHT_AR|(?:turn|switch) on $LIGHT_EN|(?:(?:turn|switch) )?$LIGHT_EN on",
        "torch off" to "$CLOSE_AR $LIGHT_AR|(?:turn|switch) off $LIGHT_EN|(?:(?:turn|switch) )?$LIGHT_EN off",
        "press volume_up" to "(?:ارفع|عل|زد) $SOUND_AR|(?:turn up|raise|increase) $SOUND_EN|(?:turn )?$SOUND_EN up",
        "press volume_down" to "(?:قصر|نزل|اخفض|وطي|خفف|قلل|هدي) $SOUND_AR|(?:turn down|lower|decrease|reduce) $SOUND_EN|(?:turn )?$SOUND_EN down",
        "volume mute" to "اكتم $SOUND_AR|mute (?:the |my )?(?:volume|sound|media)",
        "volume unmute" to "(?:الغ|فك|شيل) (?:كتم الصوت|الكتم)|unmute (?:the |my )?(?:volume|sound|media)",
        "media pause" to "$CLOSE_AR (?:الاغنيه|الاغاني|الموسيقي)|(?:pause|stop) (?:the )?(?:music|song)",
        "media play" to "(?:شغل|كمل) الموسيقي|كمل (?:الاغنيه|الاغاني)|(?:play|resume|continue) (?:the )?music|(?:resume|continue) the song",
        "media next" to "(?:(?:شغل|عط|عطني|حط) ا|(?:روح|انتقل) ل|ا)لاغنيه $NEXT_AR|(?:(?:play|skip to|go to) )?(?:the )?next $TRACK|skip (?:this|the) $TRACK",
        "media previous" to "(?:(?:شغل|عط|عطني|حط|رجع) ا|(?:ارجع|روح) ل|ا)لاغنيه $LAST_AR|(?:(?:play|go back to|go to) )?(?:the )?previous $TRACK",
        "press notifications" to "(?:افتح|نزل|ورني|اعرض) الاشعارات|(?:open|show|show me) (?:the |my )?notifications",
        "press recents" to "(?:افتح|ورني|اعرض) التطبيقات (?:الاخيره|المفتوحه)|(?:open|show|show me) (?:the |my )?recent apps",
        "scroll up" to "scroll up|page up|(?:مرر|اطلع|ارفع)(?: (?:الشاشه|الصفحه))? (?:ل?فوق|ل?لاعلي)",
        "scroll down" to "scroll down|page down|(?:مرر|انزل|نزل)(?: (?:الشاشه|الصفحه))? (?:ل?تحت|ل?لاسفل)",
        "press home" to "go home|(?:(?:go|take me) to )?(?:the )?home screen|(?:(?:افتح|رجعني|ودني) ا|(?:ارجع|روح|رجعني|ودني) ل|ا)لشاشه الرييسيه",
        "press back" to "(?:go )?back|(?:ارجع|رجعني)(?: (?:ل?ورا|للخلف|للصفحه (?:السابقه|اللي قبل(?:ها)?)))?|رجوع",
    ).map { (command, words) -> command to Regex(words) }
    private fun direct(text: String) = direct.firstOrNull { (_, words) -> words.matches(text) }?.first

    private val opens = Regex("^(?:open(?: up)?|launch|افتح|ادخل(?: على)?) (.+)$")
    /** These can also mean a place, a song or a tab, so only names that are surely an app count. */
    private val starts = Regex("^(?:start|run|go to|شغل|(?:روح|ودني|دخلني)(?: على| الى)?) (.+)$")
    private val shows = Regex("^(?:show(?: me)?|ورني|اعرض|ابي|ابغي|ابغى) (.+)$")
    private val article = Regex("^(?:the|my) ")
    private val program = Regex("^(?:تطبيق|برنامج) | app$")

    /** The whole rest of the sentence must be one app's name. "افتح واتساب وارسل" is a task for the model. */
    private fun app(key: String, apps: AppNames): String? {
        val open = opens.find(key)?.groupValues?.get(1)
        val name = open ?: starts.find(key)?.groupValues?.get(1) ?: return null
        val sure = open != null || program.containsMatchIn(name)
        val names = listOf(name, name.replace(program, ""), name.replace(article, ""), name.replace(article, "").replace(program, "")).flatMap {
            // "ودني لليوتيوب". Speech recognizers also write "تفتح لي اليوتيوب" as "تفتح لليوتيوب".
            if (it.startsWith("لل")) listOf(it, "ال" + it.drop(2)).filter { to -> open == null || to == it || apps.known(to) != null } else listOf(it)
        }
        // The package is exact. A label could match another app if this one was removed meanwhile.
        return names.distinct().mapNotNull { if (sure) apps.find(it) else apps.known(it) }.distinct().singleOrNull()?.let { "open \"$it\"" }
    }

    // Accept only a complete open request followed by a known system page.
    // Never strip qualifiers from other commands or run a prefix of a longer task.
    private fun openPage(key: String): String? = (opens.find(key) ?: shows.find(key) ?: Regex("^go to (.+)$").find(key))?.groupValues?.get(1)

    private fun settings(key: String): String? {
        val page = openPage(key) ?: return null
        settingFor(page)?.let { return it }
        // Both sides must be exact page names. Do not recursively interpret a second correction.
        if (page.length > 128) return null
        val cue = replacement.find(page) ?: return null
        val original = settingFor(page.take(cue.range.first)) ?: return null
        val tail = page.substring(cue.range.last + 1)
        val revised = settingFor(openPage(PlainRequest.of(tail)) ?: tail) ?: return null
        if (original == "settings home" || revised == "settings home" || original == revised) return null
        return revised
    }

    private val pages: Map<String, String> = buildMap {
        fun page(name: String, words: String) = words.split('|').forEach { put(NumberRequest.fold(it), "settings $name") }
        page("home", "settings|الاعدادات|اعدادات الجوال")
        page("about", "about phone|about phone settings|حول الهاتف|اعدادات حول الهاتف")
        page("apps", "apps settings|installed apps settings|اعدادات التطبيقات")
        page("language", "language settings|system language settings|اعدادات اللغة|اعدادات لغة النظام")
        page("bluetooth", "bluetooth settings|اعدادات bluetooth|اعدادات البلوتوث|اعدادات بلوتوث")
        page("display", "display settings|اعدادات الشاشة")
        page("battery", "battery settings|اعدادات البطارية")
        page("battery_saver", "battery saver settings|اعدادات توفير الطاقة|اعدادات توفير البطارية")
        page("notifications", "notification settings|notifications settings|اعدادات الاشعارات|اعدادات اشعارات")
        page("sound", "sound settings|اعدادات الصوت")
        page("wifi", "wifi settings|wi‑fi settings|wi-fi settings|wi fi settings|اعدادات wifi|اعدادات wi-fi|اعدادات wi‑fi|اعدادات wi fi|اعدادات الواي فاي|اعدادات الوايفاي|اعدادات واي فاي|اعدادات وايفاي")
        page("accessibility", "accessibility settings|اعدادات امكانية الوصول")
        page("storage", "storage settings|phone storage settings|اعدادات التخزين|اعدادات مساحة التخزين")
        page("date_time", "date and time settings|date & time settings|اعدادات التاريخ والوقت|اعدادات الوقت والتاريخ")
        page("location", "location settings|اعدادات الموقع|اعدادات الموقع الجغرافي")
        page("default_apps", "default apps settings|default app settings|اعدادات التطبيقات الافتراضية")
        page("network", "network settings|network & internet settings|network and internet settings|اعدادات الشبكة|اعدادات الشبكة والانترنت")
        page("keyboard", "on-screen keyboard settings|on‑screen keyboard settings|onscreen keyboard settings|on screen keyboard settings|اعدادات لوحة المفاتيح على الشاشة|اعدادات لوحة المفاتيح الظاهرية")
        page("alarms", "alarms|my alarms|the alarms|المنبهات|المنبه")
        page("timers", "timers|my timers|the timers|المؤقتات|المؤقت|الموقتات|الموقت")
        page("data_usage", "data usage|data usage settings|mobile data usage|استخدام البيانات|استهلاك البيانات|استهلاك النت|اعدادات استخدام البيانات")
        page("vpn", "vpn settings|اعدادات vpn|اعدادات في بي ان")
        page("cast", "cast settings|screen cast settings|اعدادات البث|اعدادات بث الشاشة|اعدادات ارسال الشاشة")
    }

    /** The notification settings of the phone can become those of one app, and some page names begin with another one. */
    internal fun longerPage(page: String) = pages[page].let { it != null && (it == "settings notifications" || pages.any { (other, line) -> line != it && other.startsWith("$page ") }) }

    private fun settingFor(page: String): String? = NumberRequest.fold(page).let { pages[it] ?: pages[it.replace(article, "")] }
}
