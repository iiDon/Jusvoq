package app.jusvoq.android

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField

/**
 * Questions the phone answers itself. The whole sentence must be the question: a place, another day, a number
 * or a second request gives null, and the model decides.
 */
internal enum class PhoneQuestion {
    TIME, DATE, HIJRI, BATTERY, CHARGING, VOLUME;

    companion object {
        private const val WHAT_AR = "(?:كم|وش|ايش|شو|ما|ما هو|ماهو|ما هي|ماهي)"
        private const val NOW_AR = "(?: (?:الحين|الان|هالحين|ذحين|دحين|حاليا))?"
        private const val PHONE_AR = "(?:الجوال|جوالي|الهاتف|هاتفي|التلفون)"
        private const val HIJRI_AR = "(?:ال|بال)?هجري"
        private const val WHAT = "what(?:s| is)"
        private const val NOW = "(?: (?:right )?now)?"

        // Folded spellings, see [NumberRequest.fold]. Apostrophes are already gone.
        private val patterns = listOf(
            TIME to "(?:الحين )?$WHAT_AR (?:صارت )?(?:الساعه|الوقت)$NOW_AR|الساعه كم$NOW_AR|" +
                "what time is it$NOW|$WHAT the (?:current )?time$NOW|(?:(?:can|could) you )?tell me (?:the time|what time it is)$NOW",
            DATE to "(?:وش|ايش|شو|ما|ما هو|ماهو) اليوم|اليوم (?:وش|ايش|اي يوم)|(?:اي|وش|ايش) يوم اليوم|" +
                "$WHAT_AR (?:التاريخ|تاريخ اليوم|التاريخ اليوم)(?: (?:ال|بال)ميلادي)?|اليوم (?:كم|وش) التاريخ|التاريخ كم|اليوم كم(?: (?:في |ب)الشهر)?|كم اليوم(?: في| ب)الشهر|" +
                "what (?:day|date) is (?:it|today|it today)|what day of the week is it(?: today)?|" +
                "$WHAT (?:the|todays) date(?: today)?|(?:(?:can|could) you )?tell me (?:the|todays) date|todays date",
            HIJRI to "$WHAT_AR (?:التاريخ|تاريخ اليوم|التاريخ اليوم|اليوم) $HIJRI_AR(?: اليوم)?|(?:اليوم )?كم $HIJRI_AR(?: اليوم)?|" +
                "$WHAT (?:the|todays) (?:hijri|islamic) date(?: today)?|(?:todays )?hijri date(?: today)?|" +
                "$WHAT (?:the|todays) date(?: today)? in (?:the )?(?:hijri|islamic)(?: calendar)?",
            BATTERY to "كم (?:(?:صارت|وصلت|نسبه|مستوي) )?(?:البطاريه|بطاريه $PHONE_AR|بطاريتي)$NOW_AR|البطاريه كم(?: صارت)?$NOW_AR|" +
                "كم (?:باقي|بقي)(?: من| في)? (?:ال)?بطاريه(?: $PHONE_AR)?$NOW_AR|كم (?:نسبه )?شحن (?:$PHONE_AR|البطاريه)$NOW_AR|كم (?:باقي|بقي|عندي|باقي عندي)(?: من)? (?:ال)?(?:شحن|بطاريه)|كم (?:نسبه )?الشحن|الشحن كم|كم (?:البطاريه|الشحن) عندي|" +
                "$WHAT (?:my|the) (?:phones? )?battery(?: level| percentage| at)?$NOW|battery (?:level|percentage)|" +
                "how much battery (?:do i have(?: left)?|is left|left|is there)$NOW",
            CHARGING to "هل (?:$PHONE_AR|البطاريه) (?:قاعد |قاعده )?(?:يشحن|تشحن)$NOW_AR|هل يشحن $PHONE_AR$NOW_AR|" +
                "is (?:my|the) (?:phone|battery|phones battery)(?: still)? charging$NOW",
            VOLUME to "كم (?:مستوي )?(?:الصوت|صوت $PHONE_AR|صوت الوسايط)$NOW_AR|(?:الصوت|مستوي الصوت) (?:علي )?كم$NOW_AR|علي كم الصوت$NOW_AR|" +
                "$WHAT (?:the|my) (?:(?:media|phone|current) )?volume(?: level)?(?: at| set to)?$NOW|volume level|how loud is the volume$NOW",
        ).map { (question, pattern) -> question to Regex(pattern) }
        // "الجوال يشحن" can also be a remark, so without "هل" it needs its question mark.
        private val marked = Regex("$PHONE_AR (?:قاعد )?يشحن$NOW_AR|يشحن $PHONE_AR$NOW_AR")

        private val opening = Regex("^(?:قل لي|قول لي|قولي|قل|(?:ابي|ابغي|ودي) اعرف|خبرني|علمني|i want to know) ")
        private val end = charArrayOf('?', '؟', '!', ' ')
        private val pause = Regex("(?:\\.\\.+|…)[.…?؟! ]*$")

        /** [key] is already normalized by [QuickRequest]. A question mark is welcome here, unlike in a request to act. */
        fun from(key: String): PhoneQuestion? {
            if (key.length > 96) return null
            val bare = key.trimEnd(*end)
            val asked = key.substring(bare.length).any { it == '?' || it == '؟' }
            val text = NumberRequest.fold(PlainRequest.of(bare, free = true).replace("'", "").replace("’", "")).trimEnd(*end).replace(opening, "")
            return patterns.firstOrNull { (_, pattern) -> pattern.matches(text) }?.first
                ?: CHARGING.takeIf { asked && marked.matches(text) }
        }

        /** "كم الساعة…": a place or another time may follow. */
        fun paused(key: String): Boolean = pause.find(key)?.let { from(key.take(it.range.first)) } != null
    }
}

/** What the answers read. None of it needs a permission or the screen, and nothing is changed. */
internal interface PhoneFacts {
    enum class Power { CHARGING, PLUGGED, NONE }
    /** [power] is null when Android does not say. */
    class Battery(val percent: Int, val power: Power?)

    val now: ZonedDateTime
    val battery: Battery?
    /** Media volume in percent, zero while muted. */
    val volume: Int
}

/** One short sentence with the real value, written the way people say it. */
internal object InstantAnswer {
    private val days = listOf("Monday" to "الاثنين", "Tuesday" to "الثلاثاء", "Wednesday" to "الأربعاء", "Thursday" to "الخميس",
        "Friday" to "الجمعة", "Saturday" to "السبت", "Sunday" to "الأحد")
    // Fixed names: Arabic locales differ between phones, for example "ديسمبر" and "كانون الأول".
    private val months = listOf("January" to "يناير", "February" to "فبراير", "March" to "مارس", "April" to "أبريل", "May" to "مايو",
        "June" to "يونيو", "July" to "يوليو", "August" to "أغسطس", "September" to "سبتمبر", "October" to "أكتوبر",
        "November" to "نوفمبر", "December" to "ديسمبر")
    private val hijriMonths = listOf("Muharram" to "محرم", "Safar" to "صفر", "Rabi al-Awwal" to "ربيع الأول",
        "Rabi al-Thani" to "ربيع الآخر", "Jumada al-Ula" to "جمادى الأولى", "Jumada al-Akhirah" to "جمادى الآخرة",
        "Rajab" to "رجب", "Shaban" to "شعبان", "Ramadan" to "رمضان", "Shawwal" to "شوال",
        "Dhu al-Qadah" to "ذو القعدة", "Dhu al-Hijjah" to "ذو الحجة")

    /** Null when the phone cannot tell. The model then gets the question. */
    fun say(question: PhoneQuestion, facts: PhoneFacts, english: Boolean): String? {
        val said = try {
            when (question) {
                PhoneQuestion.TIME -> facts.now.let { time(it.hour, it.minute) }
                PhoneQuestion.DATE -> date(facts.now.toLocalDate())
                PhoneQuestion.HIJRI -> hijri(facts.now.toLocalDate())
                PhoneQuestion.BATTERY -> facts.battery?.let(::battery)
                PhoneQuestion.CHARGING -> facts.battery?.let(::charging)
                PhoneQuestion.VOLUME -> volume(facts.volume)
            }
        } catch (_: RuntimeException) {
            null // a system service failed, or the date is outside the Hijri tables
        } ?: return null
        return if (english) said.en else said.ar
    }

    private fun time(hour: Int, minute: Int): Said {
        val h = (hour + 11) % 12 + 1
        val part = when (hour) {
            0 -> if (minute == 0) "منتصف الليل" else "بعد منتصف الليل"
            1, 2 -> "بعد منتصف الليل"
            3, 4 -> "الفجر"
            in 5..11 -> "صباحًا"
            in 12..14 -> "الظهر"
            15, 16 -> "العصر"
            else -> "مساءً"
        }
        val spokenHour = when (h) { 1 -> "وحدة"; 2 -> "ثنتين"; else -> "$h" }
        val minutes = when (minute) {
            0 -> ""
            15 -> " وربع"
            30 -> " ونص"
            else -> " و" + LocalReply.length(minute * 60, english = false)
        }
        val clock = when {
            minute != 0 -> "$h:${minute.toString().padStart(2, '0')} ${if (hour < 12) "AM" else "PM"}"
            hour == 0 -> "12 midnight"
            hour == 12 -> "12 noon"
            else -> "$h ${if (hour < 12) "AM" else "PM"}"
        }
        return Said("It's $clock.", "الساعة $spokenHour$minutes $part.")
    }

    private fun date(day: LocalDate): Said {
        val name = days[day.dayOfWeek.value - 1]
        val month = months[day.monthValue - 1]
        return Said("Today is ${name.first}, ${month.first} ${day.dayOfMonth}.", "اليوم ${name.second} ${day.dayOfMonth} ${month.second}.")
    }

    private fun hijri(day: LocalDate): Said {
        val date = HijrahDate.from(day)
        val name = days[day.dayOfWeek.value - 1]
        val month = hijriMonths[date.get(ChronoField.MONTH_OF_YEAR) - 1]
        val number = date.get(ChronoField.DAY_OF_MONTH)
        val year = date.get(ChronoField.YEAR)
        return Said("Today is ${name.first}, $number ${month.first} $year, by the Umm al-Qura calendar.",
            "اليوم ${name.second} $number ${month.second} $year، حسب تقويم أم القرى.")
    }

    private fun battery(b: PhoneFacts.Battery) = when (b.power) {
        PhoneFacts.Power.CHARGING -> Said("The battery is at ${b.percent}% and charging.", "البطارية ${b.percent}%، والجوال يشحن.")
        PhoneFacts.Power.PLUGGED -> Said("The battery is at ${b.percent}%, and the phone is plugged in.", "البطارية ${b.percent}%، والجوال على الشاحن.")
        else -> Said("The battery is at ${b.percent}%.", "البطارية ${b.percent}%.")
    }

    private fun charging(b: PhoneFacts.Battery) = when (b.power) {
        PhoneFacts.Power.CHARGING -> Said("Yes, it's charging. The battery is at ${b.percent}%.", "إيه، يشحن. البطارية ${b.percent}%.")
        // Full, or held at a limit that protects the battery.
        PhoneFacts.Power.PLUGGED -> Said("It's plugged in but not charging now. The battery is at ${b.percent}%.",
            "الجوال على الشاحن، بس ما يشحن الحين. البطارية ${b.percent}%.")
        PhoneFacts.Power.NONE -> Said("No, it isn't charging. The battery is at ${b.percent}%.", "لا، ما يشحن. البطارية ${b.percent}%.")
        null -> null
    }

    private fun volume(percent: Int) = if (percent == 0) Said("The media volume is muted.", "صوت الوسائط مكتوم.")
        else Said("The media volume is $percent%.", "صوت الوسائط $percent%.")

    /** The values of Android's battery broadcast. */
    fun battery(level: Int, scale: Int, status: Int, plugged: Int): PhoneFacts.Battery? {
        if (level < 0 || scale <= 0) return null
        val power = when {
            status == BatteryManager.BATTERY_STATUS_CHARGING -> PhoneFacts.Power.CHARGING
            plugged == 0 -> PhoneFacts.Power.NONE
            plugged < 0 || status == BatteryManager.BATTERY_STATUS_UNKNOWN -> null
            else -> PhoneFacts.Power.PLUGGED
        }
        return PhoneFacts.Battery((level * 100L / scale).toInt().coerceIn(0, 100), power)
    }
}

/** The phone's side of [PhoneFacts]. */
internal class DeviceFacts(private val context: Context) : PhoneFacts {
    private val controls = DeviceControls(context)
    override val now: ZonedDateTime get() = ZonedDateTime.now()
    override val volume get() = controls.level

    // Android keeps the last battery broadcast. Without a receiver this only reads it.
    override val battery get() = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
        InstantAnswer.battery(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), it.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            it.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN), it.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
    }
}
