package app.jusvoq.android

/** A Settings intent can be accepted without reaching the requested page. */
internal object SettingsNavigation {
    private const val FALLBACK = "Page unavailable. Requested general Settings. Inspect the screen before using search."
    private const val UNAVAILABLE = "Could not launch Settings. Ask the user to open it manually."

    inline fun request(page: String, launch: (String) -> Boolean): String {
        if (launch(page)) return "Requested settings $page; verify the resulting screen"
        // Even a successful fallback invalidates every subsequent target in this batch.
        if (page != "home" && launch("home")) throw ActionFailed(FALLBACK)
        throw ActionFailed(UNAVAILABLE)
    }

    /** Agent.act prefixes the failed line. Only translate known launch failures. */
    fun failureReply(line: String, error: String, english: Boolean): String? {
        if (!line.startsWith("settings ")) return null
        return when (error) {
            "$line: $FALLBACK" -> if (english) "I couldn't open that page. Try searching in Settings."
                else "ما قدرت أفتح الصفحة المطلوبة. جرّب البحث في الإعدادات."
            "$line: $UNAVAILABLE" -> if (english) "I couldn't open Settings. Please open it manually."
                else "ما قدرت أفتح الإعدادات. افتحها يدويًا."
            else -> null
        }
    }
}
