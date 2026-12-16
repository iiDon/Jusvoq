package app.jusvoq.android

/** Match complete, explicit navigation requests only. Never infer a destination from a fragment. */
internal object QuickRequest {
    private val spaces = Regex("\\s+")
    private val marks = Regex("[\u064B-\u065F\u0640]")

    private fun normalized(text: String) = text.lowercase().trim().trimEnd('.', '!')
        .replace(marks, "").replace('إ', 'ا').replace('أ', 'ا').replace(spaces, " ").trim()

    data class Clarification(val text: String, val speak: Boolean)

    fun clarification(english: Boolean, quiet: Boolean, silent: Boolean, busy: Boolean): Clarification? {
        if (silent || busy) return null
        val text = if (english) "What would you like me to do?" else "وش تبغاني أسوي؟"
        return Clarification(text, speak = !quiet)
    }

    fun followUp(text: String) = normalized(text) in setOf(
        "again", "one more time", "a little more", "مرة ثانية", "مرة اخرى", "شوي زيادة"
    )

    fun stop(text: String) = normalized(text) in setOf(
        "توقف", "وقف", "وقف التنفيذ", "الغ التنفيذ", "stop", "stop now", "cancel task"
    )

    fun command(text: String, guide: Boolean): String? {
        if (guide) return null
        return when (normalized(text)) {
            "scroll up", "مرر لفوق", "مرر للاعلى", "مرر فوق" -> "scroll up"
            "scroll down", "مرر لتحت", "مرر للاسفل", "مرر تحت" -> "scroll down"
            "go home", "go to home screen", "افتح الشاشة الرئيسية", "ارجع للشاشة الرئيسية" -> "press home"
            "open settings", "افتح الاعدادات", "افتح اعدادات الجوال" -> "settings home"
            "open bluetooth settings", "افتح اعدادات البلوتوث" -> "settings bluetooth"
            "open display settings", "افتح اعدادات الشاشة" -> "settings display"
            "open battery settings", "افتح اعدادات البطارية" -> "settings battery"
            "open notification settings", "افتح اعدادات الاشعارات" -> "settings notifications"
            "open sound settings", "افتح اعدادات الصوت" -> "settings sound"
            "open wifi settings", "open wi-fi settings", "افتح اعدادات الواي فاي" -> "settings wifi"
            "open accessibility settings", "افتح اعدادات امكانية الوصول" -> "settings accessibility"
            else -> null
        }
    }
}
