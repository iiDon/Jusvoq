package app.jusvoq.android

/**
 * "Search YouTube for …", "navigate to …" and "where is the nearest pharmacy" as the whole sentence. The words are free
 * text, so any sign of a second task, a correction, a pointer to the screen or an in-app place gives null, and the model decides.
 */
internal object LinkRequest {
    private const val MAX_KEY = 160
    private const val MAX_TEXT = 100
    private const val MAX_WORDS = 12

    private fun any(words: Collection<String>) = words.joinToString("|", "(", ")") { Regex.escape(it) }
    private fun set(words: String) = words.trim().split(Regex("\\s+")).toSet()

    // Gmail and other apps are left out: whether they take a search is only known on the phone.
    private val APP = any(AppLinks.namesOf(AppLinks.YOUTUBE, AppLinks.MAPS, AppLinks.STORE, AppLinks.X) +
        // "Search the web" may want an answer, not a browser.
        listOf("google", "قوقل", "جوجل", "غوغل"))
    // A music app may start playing at once, so only a request to play goes there.
    private val PLAYER = any(AppLinks.namesOf(AppLinks.YOUTUBE, AppLinks.SPOTIFY, AppLinks.ANGHAMI, AppLinks.YOUTUBE_MUSIC))
    private const val IN = "(?:في |علي |ب)"

    /** Which group holds the app. The other one holds the words. */
    private class Form(pattern: String, val app: Int, val play: Boolean = false) { val regex = Regex(pattern) }
    private val searches = listOf(
        Form("(?:ابحثي?|دوري?)(?: لي)? $IN$APP (?:عن|علي) (.+)", app = 1),
        Form("(?:ابحثي?|دوري?)(?: لي)?(?: (?:عن|علي))? (.+?) $IN$APP", app = 2),
        // Speech recognizers lose the first word of "ابحث في اليوتيوب عن …".
        Form("في $APP عن (.+)", app = 1),
        Form("search (?:(?:on|in) )?$APP for (.+)", app = 1),
        Form("(?:search(?: for)?|look up|look for) (.+?) (?:on|in) $APP", app = 2),
        Form("شغلي?(?: لي)? (?:في|علي|من) $PLAYER (.+)", app = 1, play = true),
        Form("شغلي?(?: لي)? (.+?) (?:في |علي |من |ب)$PLAYER", app = 2, play = true),
        Form("play (.+?) (?:on|in) $PLAYER", app = 2, play = true),
    )

    private const val NEAR_AR = "(?: (?:مني|لي|عندي|حولي|جنبي|من هنا|من موقعي))?"
    private const val ASK_AR = "(?:(?:وين|اين|فين)(?: القي| الاقي| فيه)?|(?:دور|ابحث|دلني|ابي|ابغي|ابغا|ورني|وريني)(?: لي)?(?: علي| عن)?)"
    private const val ASK_EN = "(?:where(?: is|'s|s)|(?:find|show)(?: me)?|search for|look for|locate|i need)"
    private val nearest = listOf(
        "(?:$ASK_AR )?اقرب (.+?)$NEAR_AR",
        "(?:ودني|وديني|خذني) (?:الي |ل)اقرب (.+?)$NEAR_AR",
        "$ASK_AR (.+?) قريبه?$NEAR_AR",
        "(?:$ASK_EN |navigate to |directions to )?(?:the )?(?:nearest|closest) (.+?)(?: to me| near me)?",
        "(?:$ASK_EN )?(?:(?:a|an|the|some) )?(.+?) (?:near me|nearby|close to me|around me|around here|near here)",
    ).map(::Regex)
    private val kindsAr = set("""صيدليه مستشفي مستوصف عياده محطه بنزين مطعم مطاعم كافيه كوفي مقهي قهوه صراف بنك مسجد جامع مصلي سوبرماركت
        سوبر بقاله تموينات مول فندق مطار موقف مواقف مغسله حلاق صالون مخبز حديقه مكتبه ورشه بنشر مترو نادي جيم مركز سوق مدرسه جامعه بريد""")
    private val kindsEn = set("""pharmacy pharmacies drugstore hospital hospitals clinic clinics gas petrol fuel restaurant restaurants cafe cafes
        coffee bank banks atm atms mosque mosques supermarket supermarkets grocery groceries mall malls hotel hotels airport parking barber
        barbershop salon gym gyms bakery bakeries park parks school library police station stations metro market markets dentist laundry
        mechanic toilet restroom museum cinema""")

    private val routes = listOf(
        "(?:ودني|وديني) (.+)",
        "خذني ((?:الي |علي |ل).+)",
        "(?:(?:عطني|ورني|وريني|افتح|افتح لي) )?(?:الطريق|الاتجاهات|اتجاهات) ((?:الي |ل).+)",
        "(?:(?:عطني|ورني|وريني|افتح|افتح لي) )?طريق (.+)",
        "(?:navigate|drive|(?:(?:get|give me|show me|show|open) )?(?:the )?(?:(driving|walking) )?(?:directions|route)) to (.+)",
        "(?:take|get) me to (.+)",
    ).map(::Regex)
    private val now = Regex(" (?:الحين|الان|now)$")
    private val walk = Regex(" (?:مشي|مشيا|علي رجلي|علي رجولي|on foot|by foot|walking)$")
    private val drive = Regex(" (?:بالسياره|by car|driving)$")
    /** "لجده" is "to Jeddah", but "لبنان" is a name. Only known starts lose the letter. */
    private val afterTo = kindsAr + set("جده مكه دبي ابها تبوك حايل حائل نجران جازان ينبع بريده عنيزه حي شارع قصر جبل")
    /** "طريق الملك فهد" is the name of a street. */
    private val street = Regex("(?:الملك|الامير|الاميره|الامام|الشيخ|ال?خليفه) .+")

    /** The correction, either-or, condition or pointer in one of these needs the conversation or the screen. */
    private val others = set("""لا مو مب مش ليس بل قصدي اقصد بدل بدال او ثم بعدين بعدها وبعدين وبعدها اذا لو لما عشان علشان و هذا هذي هذه هذاك هذيك ذا ذي
        هنا هناك اللي الذي التي نفسه نفسها لحظه خلاص افتح ارسل اتصل
        no not mean meant actually instead rather sorry wait then or if unless until this these those here there open send share""")
    private val whole = set("it that him her them something anything one شي شيء اي حاجه واحد")
    private val cut = set("و في من عن علي الي ال the a an of for and in on to with by my")
    private val taskAr = Regex("و(?:ارسل|رسل|ابعث|افتح|شغل|حط|سو|سوي|اتصل|دق|كلم|اكتب|قل|قول|خبر|علم|انسخ|اختر|اختار|اضغط|خل|خلي|ارجع|اطلع|ادخل|" +
        "اشتر|اشتري|احجز|حمل|نزل|احفظ|عط|عطني|اعط|جب|جيب|هات|لخص|اقرا|شوف|طف|طفي|ارفع|قصر|وقف|اقفل|سكر|صور|اسال|اطلب|اضف|ضيف|امسح|احذف|" +
        "قارن|ترجم|رتب|ابحث|دور|ودن|ذكر|عد|كمل|انتظر|ابدا|شارك|مر|عد|خذ|اجلس|انشر|علق|تاكد|اشترك|ثبت|ابي|ابغي|ابغا)(?:ي|ه|ها|هم|ني|لي|له|لها|لهم|لنا|يه|يها)?")
    private val taskEn = Regex("(?:.* )?and (?:send|open|play|share|tell|call|text|message|show|save|copy|read|tap|click|press|buy|order|book|" +
        "download|install|set|turn|go|start|stop|write|post|reply|forward|compare|find|search|pick|choose|close|add|delete|remove|navigate|" +
        "take|make|let|give|remind|translate|summarize|summarise|pause|skip|like|subscribe|check|see|get|put|scroll|select|look)(?: .*)?")
    // Several sentences or parts, or an address. ACTION_WEB_SEARCH would open an address.
    private val parts = Regex("[,،;؛…?؟!\\n\\r]|\\.\\.|[.:] |://")
    private val resultPick = Regex("(?:first|second|third|last|top) (?:result|video|one)|(?:اول|ثاني|ثالث|اخر) (?:نتيجه|واحد|واحده)")

    /** "شغل الترجمة في يوتيوب" switches something on inside the app, and "play the video" means one on the screen. */
    private val features = set("""الترجمه الصوت الوضع المظهر الثيم الاشعارات التنبيهات التشغيل الميزه ميزه خاصيه الخاصيه الفيديو المقطع الاغنيه التالي
        السابق التاريخ the it next previous subtitles captions""")
    /** Places inside an app or on the phone. "Navigate to settings" is not a trip. */
    private val inside = set("""الاعدادات اعدادات الصفحه صفحه الشاشه شاشه الرسايل الرسائل رسايل رسائل المحادثه المحادثات محادثه القايمه القائمه الرئيسيه تطبيق التطبيق
        التطبيقات الملف ملف ملفي البروفايل الحساب حساب حسابي الصور المعرض الاستديو الالبوم البحث السله الفيديو فيديو المقطع الاشعارات الكاميرا المتصفح
        الموقع موقع الرابط رابط القناه قناه فوق تحت ورا قدام اول اخر الاول الاخير الثاني التالي السابق البدايه النهايه القسم قسم زر الزر
        settings setting page screen menu app apps tab messages message chat chats profile account top bottom back next previous first last second
        inbox photos gallery section link website site url folder file files home homepage button video channel search results""")
    private val personal = set("""بيت بيتي البيت المنزل منزلي الدوام دوامي الشغل شغلي العمل عملي المكتب مكتبي
        work office my mom mom's dad dad's house place""")
    /** Another start, a stop on the way, a time or a way to travel that the command does not carry. */
    private val terms = set("""من الي عن مع بدون قبل بعد عبر مرور بكره بكرا الليله الصبح العصر بالباص بالقطار بالمترو بالدراجه تجنب عند فاتح فاتحه فاتحين مفتوح مفتوحه
        from to via without avoid avoiding with before after at by in and tomorrow tonight later through stopping""")
    private val alsoThere = Regex("و(?:ال|لل)\\p{L}+")
    private val domain = Regex("\\S\\.\\p{L}")

    private val politeEnd = Regex("[,،]? (?:please|for me|لو سمحت|من فضلك|بليز)$")

    /** [key] is normalized by [QuickRequest]. [raw] is the same sentence as it was said, for the spelling of the words. */
    fun command(key: String, apps: AppNames, raw: String = key): String? {
        if (key.length > MAX_KEY || raw.trim().any { it == '\n' || it == '\r' }) return null
        val bare = key.trimEnd('?', '؟', ' ')
        val text = plain(key)
        val maps = apps.has(AppLinks.MAPS)
        if (maps) near(Rules.norm(PlainRequest.of(key).trimEnd('?', '؟', ' ').replace('’', '\'')))?.let { return "search ${AppLinks.quote(AppLinks.MAPS)} ${AppLinks.quote(spelled(it, raw))}" }
        // Only a question about a place may end in a question mark.
        if (PlainRequest.of(key, free = true).last() in "?؟") return null
        if (maps) route(text, apps)?.let { (place, by) -> return "route ${AppLinks.quote(spelled(place, raw))}" + if (by.isEmpty()) "" else " $by" }
        return search(text, apps)?.let { (app, words) -> "search ${AppLinks.quote(app)} ${AppLinks.quote(spelled(words, raw))}" }
    }

    private fun plain(key: String) = Rules.norm(PlainRequest.of(key, free = true).trimEnd('?', '؟', ' ').replace('’', '\'')).replace(politeEnd, "")

    /** The [command] of this sentence should play what it finds, so its results are only half of the request. */
    fun plays(key: String) = plain(key).let { text -> searches.firstOrNull { it.regex.matches(text) }?.play == true }

    private fun search(text: String, apps: AppNames): Pair<String, String>? {
        for (form in searches) {
            val found = form.regex.matchEntire(text)?.groupValues ?: continue
            val app = AppLinks.app(found[form.app]) ?: return null
            val words = found[3 - form.app].trim()
            if (!free(words) || form.play && words.substringBefore(' ') in features) return null
            return (app to words).takeIf { app == AppLinks.GOOGLE || apps.has(app) }
        }
        return null
    }

    private fun near(text: String): String? {
        val what = nearest.firstNotNullOfOrNull { it.matchEntire(text) }?.groupValues?.get(1)?.trim() ?: return null
        val words = what.split(' ')
        if (words.size > 4 || !free(what) || words.any { it in inside || it in terms }) return null
        return what.takeIf { words[0] in kindsAr || words.any { it in kindsEn } }
    }

    private fun route(text: String, apps: AppNames): Pair<String, String>? {
        val found = routes.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val said = found.groupValues.last().replace(now, "")
        var by = when (found.groupValues.getOrNull(1)) { "walking" -> "walk"; "driving" -> "drive"; else -> "" }
        if (text.startsWith("drive ")) by = "drive"
        val rest = said.replace(walk, "").also { if (it != said) by = "walk" }.let { r -> r.replace(drive, "").also { if (it != r) by = "drive" } }
        val place = destination(rest) ?: return null
        val words = place.split(' ')
        if (!free(place) || domain.containsMatchIn(place) || words.any { it in inside || it in personal || it in terms || alsoThere.matches(it) }) return null
        if (text.contains("طريق $place") && !text.contains("الطريق") && street.matches(place)) return null
        // "ودني لليوتيوب" opens an app.
        if (listOf(place, place.removePrefix("ال")).any { apps.find(it) != null || AppLinks.app(it) != null }) return null
        return place to by
    }

    /** Takes the "to" off the place. Null when the first letter may belong to its name. */
    private fun destination(text: String): String? {
        val place = text.removePrefix("الي ").removePrefix("علي ").trim()
        return when {
            place.startsWith("لل") -> "ال" + place.drop(2)
            place.startsWith('ل') -> place.drop(1).takeIf { it.substringBefore(' ') in afterTo }
            else -> place
        }
    }

    /** Words that stand on their own: one topic, nothing after it. */
    private fun free(words: String): Boolean {
        val all = words.split(' ')
        return words.length in 2..MAX_TEXT && all.size <= MAX_WORDS && words.any { it.isLetterOrDigit() } &&
            words !in whole && all.last() !in cut && all.none { it in others || taskAr.matches(it) } &&
            !parts.containsMatchIn(words) && !taskEn.matches(words) && !resultPick.containsMatchIn(words)
    }

    /** The same words with the user's own spelling and capitals. Falls back to the folded ones. */
    private fun spelled(words: String, raw: String): String {
        val said = AppLinks.clean(raw).trimEnd('.', '!', '?', '؟', ' ').split(' ')
        val wanted = words.split(' ')
        val at = java.util.Collections.indexOfSubList(said.map { Rules.norm(it.replace('’', '\'')) }, wanted)
        if (at >= 0) return said.subList(at, at + wanted.size).joinToString(" ")
        // "لجدة" holds the place behind its first letter.
        val bare = said.map { if (it.startsWith("لل")) "ال" + it.drop(2) else if (it.startsWith('ل')) it.drop(1) else it }
        val to = java.util.Collections.indexOfSubList(bare.map { Rules.norm(it) }, wanted)
        return if (to < 0) words else (listOf(bare[to]) + said.subList(to + 1, to + wanted.size)).joinToString(" ")
    }
}
