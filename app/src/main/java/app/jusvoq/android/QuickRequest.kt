package app.jusvoq.android

/** Match complete, explicit navigation requests only. Never infer a destination from a fragment. */
internal object QuickRequest {
    private val spaces = Regex("\\s+")
    private val marks = Regex("[\u064B-\u065F\u0640]")
    // Treat direction marks and isolates as boundaries. Never join fragments or accept overrides.
    private val direction = Regex("[\u061C\u200E\u200F\u2066-\u2069]")

    private fun normalized(text: String) = text.lowercase().replace(direction, " ").trim().trimEnd('!')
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

    private fun unfinishedCorrection(text: String): Boolean {
        // Most recognition updates are unrelated. Avoid scanning them with the full pattern.
        if (!text.endsWith("mean") && !text.endsWith("meant") &&
            !text.endsWith("قصدي") && !text.endsWith("اقصد") &&
            !text.endsWith(" open") && !text.endsWith(" افتح") &&
            !text.endsWith(" افتح لي") && !text.endsWith(" افتحلي")
        ) return false
        // Only a standalone cue or a complete shortcut followed by one. Leave prose to the model.
        val cue = correction.find(text) ?: return false
        val original = text.take(cue.range.first).trimEnd(' ', '.', '…', ',', '،', '—', '-')
        return original.isEmpty() || original in repeats || commandFor(original) != null
    }

    @JvmInline
    value class Match private constructor(private val key: String) {
        private val stem get() = key.trimEnd('.', '…').trimEnd()
        val stop get() = stem in stops
        val unfinished: Boolean get() {
            val text = stem
            // Speech recognizers may omit punctuation even after an explicit correction cue.
            // A recognizer can leave a comma after the cue. Never strip it from an action.
            if (unfinishedCorrection(text.trimEnd(',', '،', ' '))) return true
            return (key.endsWith("..") || key.endsWith('…')) && (text in repeats || commandFor(text) != null)
        }
        val repeat get() = key in repeats
        val command get() = commandFor(key)

        companion object {
            fun from(text: String) = Match(normalized(text))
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
    fun command(text: String, guide: Boolean): String? = if (guide) null else Match.from(text).command

    private fun commandFor(key: String): String? {
        return when (key) {
            "scroll up", "page up", "مرر لفوق", "مرر للاعلى", "مرر فوق", "اطلع فوق", "اطلع لفوق" -> "scroll up"
            "scroll down", "page down", "مرر لتحت", "مرر للاسفل", "مرر تحت", "انزل تحت", "انزل لتحت" -> "scroll down"
            "go home", "go to home screen", "go to the home screen", "home screen", "افتح الشاشة الرئيسية",
            "ارجع للشاشة الرئيسية", "روح للشاشة الرئيسية", "الشاشة الرئيسية" -> "press home"
            "back", "go back", "ارجع", "رجوع", "ارجع ورا", "ارجع لورا", "ارجع للخلف" -> "press back"
            else -> settings(key)
        }
    }

    // Accept only a complete open request followed by a known system page.
    // Never strip qualifiers from other commands or run a prefix of a longer task.
    private fun openPage(key: String): String? {
        val request = key.removePrefix("please ").removePrefix("لو سمحت ")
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
            else -> null
        }
    }
}
