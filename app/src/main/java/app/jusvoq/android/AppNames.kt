package app.jusvoq.android

/**
 * Installed launcher apps by their complete name. Built once per session from (label, package) pairs,
 * so a lookup reads memory only and never asks Android.
 */
internal class AppNames(entries: List<Pair<String, String>>) {
    private val packages = entries.mapTo(HashSet()) { it.second }
    private val byName = entries.groupBy({ key(QuickRequest.normalized(it.first)) }, { it.second }).mapValues { it.value.toSet() }
    private val labels = entries.groupBy({ it.second }, { it.first })
    // One package can show two icons, such as Phone and Contacts. Opening the package may start the wrong one.
    private val twoIcons = entries.distinct().groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys

    fun has(app: String) = app in packages

    /** The only package meant by [name], which is already normalized. Null when there is none or any doubt. */
    fun find(name: String): String? {
        if (name.isEmpty()) return null
        byName[key(name)]?.let { found -> return found.singleOrNull()?.takeIf { it !in twoIcons } }
        return alias(name)
    }

    /** Only by one of the [ALIASES]: these names are an app and nothing else. */
    fun known(name: String): String? = alias(name)?.takeIf { it == find(name) }

    /** Another app's name begins with these words. */
    fun longer(name: String): Boolean = key(name).let { start ->
        byName.keys.any { it.startsWith("$start ") } || ALIASES.any { (other, ids) -> other.startsWith("$start ") && ids.none { it == find(name) } && ids.any { it in packages } }
    }

    /** What people call the installed ones of the [KNOWN] apps: the label and a few names in the spoken language. */
    fun spoken(english: Boolean): List<String> = KNOWN.flatMap { (ids, names) ->
        val app = ids.filter { it in packages }.singleOrNull() ?: return@flatMap emptyList()
        labels[app].orEmpty().take(1) + names.filter { name -> name.any { it in 'a'..'z' } == english }.take(2)
    }.distinct()

    /** With or without the Arabic article. */
    private fun alias(name: String): String? = key(name).let { ALIASES[it] ?: ALIASES["ال$it"] ?: ALIASES[it.removePrefix("ال")] }
        ?.filter { it in packages }?.singleOrNull()

    companion object {
        /** Speech and keyboards mix these spellings. */
        private fun key(name: String) = NumberRequest.fold(name)

        val NONE = AppNames(emptyList())

        /** The same as written, for [spoken]. */
        private val KNOWN: List<Pair<List<String>, List<String>>> = buildList {
            fun app(vararg packages: String, names: String) = add(packages.toList() to names.split("|"))
            app("com.whatsapp", names = "whatsapp|واتساب|واتس اب|واتس")
            app("com.google.android.youtube", names = "youtube|you tube|يوتيوب|يوتوب")
            app("com.instagram.android", names = "instagram|انستقرام|انستغرام|انستجرام|انستا")
            app("com.snapchat.android", names = "snapchat|snap|سناب|سناب شات|سنابشات")
            app("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", names = "tiktok|tik tok|تيك توك|تيكتوك")
            app("com.twitter.android", names = "twitter|تويتر|اكس")
            app("org.telegram.messenger", "org.telegram.messenger.web", names = "telegram|تيليجرام|تليجرام|تلجرام|تيليقرام|تليقرام|تلقرام")
            app("com.facebook.katana", names = "facebook|فيسبوك|فيس بوك")
            app("com.google.android.apps.maps", names = "google maps|قوقل ماب|قوقل مابس|جوجل ماب|جوجل مابس|خرائط قوقل|خرائط جوجل|الخرائط")
            app("com.android.chrome", names = "chrome|google chrome|كروم|قوقل كروم|جوجل كروم")
            app("com.google.android.gm", names = "gmail|جيميل|جي ميل")
            app("com.spotify.music", names = "spotify|سبوتيفاي")
            app("com.android.vending", names = "play store|google play|google play store|بلاي ستور|قوقل بلاي|متجر بلاي|متجر قوقل|متجر قوقل بلاي|متجر جوجل بلاي")
            app("com.sec.android.app.popupcalculator", "com.google.android.calculator", "com.android.calculator2", names = "calculator|الحاسبة|الآلة الحاسبة")
            app("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock", names = "clock|الساعة")
            app("com.samsung.android.calendar", "com.google.android.calendar", names = "calendar|التقويم")
            app(
                "com.sec.android.app.camera", "com.google.android.GoogleCamera", "com.android.camera2",
                "com.android.camera", "com.huawei.camera", "com.oplus.camera", names = "camera|الكاميرا|كاميرا|الكاميره",
            )
        }

        /** Common names that differ from the label. They count only when exactly one of the packages is installed. */
        internal val ALIASES: Map<String, List<String>> = buildMap {
            for ((packages, names) in KNOWN) for (name in names) put(key(name), packages)
        }
    }
}
