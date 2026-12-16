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

    private val repeats = setOf(
        "again", "one more time", "a little more", "مرة ثانية", "مرة اخرى", "شوي زيادة"
    )

    private val stops = setOf(
        "توقف", "وقف", "وقف التنفيذ", "الغ التنفيذ", "stop", "stop now", "cancel task"
    )

    @JvmInline
    value class Match private constructor(private val key: String) {
        val stop get() = key in stops
        val repeat get() = key in repeats
        val command get() = commandFor(key)

        companion object {
            fun from(text: String) = Match(normalized(text))
        }
    }

    fun followUp(text: String) = Match.from(text).repeat
    fun stop(text: String) = Match.from(text).stop
    fun command(text: String, guide: Boolean): String? = if (guide) null else Match.from(text).command

    private fun commandFor(key: String): String? {
        return when (key) {
            "scroll up", "مرر لفوق", "مرر للاعلى", "مرر فوق" -> "scroll up"
            "scroll down", "مرر لتحت", "مرر للاسفل", "مرر تحت" -> "scroll down"
            "go home", "go to home screen", "افتح الشاشة الرئيسية", "ارجع للشاشة الرئيسية" -> "press home"
            "open settings", "افتح الاعدادات", "افتح اعدادات الجوال" -> "settings home"
            "open about phone", "open about phone settings", "افتح حول الهاتف", "افتح اعدادات حول الهاتف" -> "settings about"
            "open apps settings", "open installed apps settings", "افتح اعدادات التطبيقات" -> "settings apps"
            "open language settings", "open system language settings", "افتح اعدادات اللغة", "افتح اعدادات لغة النظام" -> "settings language"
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
