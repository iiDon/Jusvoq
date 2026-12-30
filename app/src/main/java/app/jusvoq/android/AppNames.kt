package app.jusvoq.android

/**
 * Installed launcher apps by their complete name. Built once per session from (label, package) pairs,
 * so a lookup reads memory only and never asks Android.
 */
internal class AppNames(entries: List<Pair<String, String>>) {
    private val packages = entries.mapTo(HashSet()) { it.second }
    private val byName = entries.groupBy({ QuickRequest.normalized(it.first) }, { it.second }).mapValues { it.value.toSet() }
    // One package can show two icons, such as Phone and Contacts. Opening the package may start the wrong one.
    private val twoIcons = entries.distinct().groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys

    fun has(app: String) = app in packages

    /** The only package meant by [name], which is already normalized. Null when there is none or any doubt. */
    fun find(name: String): String? {
        if (name.isEmpty()) return null
        byName[name]?.let { found -> return found.singleOrNull()?.takeIf { it !in twoIcons } }
        return ALIASES[name]?.filter { it in packages }?.singleOrNull()
    }

    companion object {
        val NONE = AppNames(emptyList())

        /** Common names that differ from the label. They count only when exactly one of the packages is installed. */
        internal val ALIASES: Map<String, List<String>> = buildMap {
            fun app(vararg packages: String, names: String) = names.split("|").forEach { put(it, packages.toList()) }
            app("com.whatsapp", names = "whatsapp|واتساب|الواتساب|واتس اب|الواتس اب|واتس|الواتس")
            app("com.google.android.youtube", names = "youtube|يوتيوب|اليوتيوب")
            app("com.instagram.android", names = "instagram|انستقرام|الانستقرام|انستغرام|انستا|الانستا")
            app("com.snapchat.android", names = "snapchat|سناب|السناب|سناب شات|سنابشات")
            app("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", names = "tiktok|تيك توك|التيك توك|تيكتوك")
            app("com.twitter.android", names = "twitter|تويتر|اكس")
            app("org.telegram.messenger", "org.telegram.messenger.web", names = "telegram|تيليجرام|تليجرام|تلجرام|تيليقرام|تلقرام")
            app("com.facebook.katana", names = "facebook|فيسبوك|الفيسبوك|فيس بوك")
            app("com.google.android.apps.maps", names = "google maps|قوقل ماب|قوقل مابس|خرائط قوقل|الخرائط")
            app("com.android.chrome", names = "chrome|google chrome|كروم|قوقل كروم")
            app("com.google.android.gm", names = "gmail|جيميل|الجيميل")
            app("com.spotify.music", names = "spotify|سبوتيفاي")
            app(
                "com.sec.android.app.camera", "com.google.android.GoogleCamera", "com.android.camera2",
                "com.android.camera", "com.huawei.camera", "com.oplus.camera", names = "camera|الكاميرا|كاميرا|الكاميره",
            )
        }
    }
}
