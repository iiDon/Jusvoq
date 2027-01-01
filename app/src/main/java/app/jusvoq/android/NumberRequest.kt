package app.jusvoq.android

/**
 * Timers, alarms and exact volumes, the complete requests that carry a number. Every word must be understood: a name, a
 * second task, a correction or a number without its unit gives null, and the model decides. An alarm needs its part of the day,
 * because "الساعة 7" does not say morning or evening. With a day it also goes to the model: the clock app only takes the next time.
 */
internal object NumberRequest {
    private const val AND = "and"
    private const val HOUR = 3600
    private const val MINUTE = 60
    private const val MAX_TIMER = 86_400

    /** [key] is already normalized by [QuickRequest]. */
    fun command(key: String): String? {
        if (key.length > 128) return null
        val text = fold(key)
        return timer(text)?.let { "timer $it" } ?: volume(text)?.let { "volume $it" } ?: alarm(text)?.let { "alarm $it" }
    }

    // ---- words ----

    private val politeEnd = Regex("[,،]? (?:please|لو سمحت|من فضلك)$")
    private val hyphen = Regex("(?<=[\\p{L}0-9])[-\u2011](?=\\p{L})")
    private val glued = Regex("(?<=[0-9])(?=\\p{L})|(?<=\\p{L})(?=[0-9])")

    /** One spelling for letters that speech and keyboards mix, plain digits, and "و20" or "5min" as two words. */
    internal fun fold(key: String) = buildString {
        for (c in key) append(when (c) {
            'ة' -> 'ه'
            'ى', 'ئ' -> 'ي'
            'آ' -> 'ا'
            'ؤ' -> 'و'
            '٪' -> '%'
            else -> if (c.isDigit()) '0' + c.digitToInt() else c
        })
    }.replace(politeEnd, "").replace(hyphen, " ").replace(glued, " ")

    private fun numbers(vararg rows: Pair<Int, String>) =
        rows.flatMap { (n, words) -> words.split(' ').map { it to n } }.toMap()

    private val english = numbers(
        0 to "zero", 1 to "one", 2 to "two", 3 to "three", 4 to "four", 5 to "five", 6 to "six", 7 to "seven", 8 to "eight",
        9 to "nine", 10 to "ten", 11 to "eleven", 12 to "twelve", 13 to "thirteen", 14 to "fourteen", 15 to "fifteen",
        16 to "sixteen", 17 to "seventeen", 18 to "eighteen", 19 to "nineteen", 20 to "twenty", 30 to "thirty",
        40 to "forty fourty", 50 to "fifty", 60 to "sixty", 70 to "seventy", 80 to "eighty", 90 to "ninety",
    )
    // Folded spellings: Saudi and standard forms of each number.
    private val arabic = numbers(
        0 to "صفر", 1 to "واحد واحده وحده", 2 to "اثنين اثنان اثنتين اثنتان ثنتين ثنين", 3 to "ثلاث ثلاثه", 4 to "اربع اربعه",
        5 to "خمس خمسه", 6 to "ست سته", 7 to "سبع سبعه", 8 to "ثمان ثماني ثمانيه", 9 to "تسع تسعه", 10 to "عشر عشره",
        11 to "احدعش احداعش حدعش حداعش احدعشر", 12 to "اثنعش اثناعش اطنعش طنعش اثنعشر اثناعشر",
        13 to "ثلطعش ثلاثطعش ثلثطعش ثلاثتعش ثلطعشر ثلاثطعشر", 14 to "اربعطعش اربعتعش اربعطعشر", 15 to "خمسطعش خمستعش خمسطعشر",
        16 to "سطعش ستطعش ستعش سطعشر ستطعشر", 17 to "سبعطعش سبعتعش سبعطعشر", 18 to "ثمنطعش ثمانطعش ثمنتعش ثمنطعشر ثمانطعشر",
        19 to "تسعطعش تسعتعش تسعطعشر", 20 to "عشرين عشرون", 30 to "ثلاثين ثلاثون", 40 to "اربعين اربعون",
        50 to "خمسين خمسون", 60 to "ستين ستون", 70 to "سبعين سبعون", 80 to "ثمانين ثمانون", 90 to "تسعين تسعون", 100 to "ميه مايه",
    )
    /** One folded word that is a number by itself. */
    internal fun isNumber(word: String) = word in english || word in arabic || word == "hundred"

    private val teenStart = numbers(1 to "احد احدي", 2 to "اثنا اثني اثنتا اثنتي") + arabic.filterValues { it in 3..9 }
    private val arabicParts = mapOf("نص" to 2, "نصف" to 2, "ربع" to 4, "ثلث" to 3)
    private val englishParts = mapOf("half" to 2, "quarter" to 4)

    private enum class Form { ONE, TWO, MANY }
    private class Measure(val seconds: Int, val form: Form, val english: Boolean)
    private val units = buildMap {
        fun add(seconds: Int, form: Form, english: Boolean, words: String) =
            words.split(' ').forEach { put(it, Measure(seconds, form, english)) }
        add(HOUR, Form.ONE, false, "ساعه"); add(HOUR, Form.TWO, false, "ساعتين ساعتان"); add(HOUR, Form.MANY, false, "ساعات")
        add(MINUTE, Form.ONE, false, "دقيقه"); add(MINUTE, Form.TWO, false, "دقيقتين دقيقتان"); add(MINUTE, Form.MANY, false, "دقايق")
        add(1, Form.ONE, false, "ثانيه"); add(1, Form.TWO, false, "ثانيتين ثانيتان"); add(1, Form.MANY, false, "ثواني ثوان")
        add(HOUR, Form.ONE, true, "hour hr"); add(HOUR, Form.MANY, true, "hours hrs")
        add(MINUTE, Form.ONE, true, "minute min"); add(MINUTE, Form.MANY, true, "minutes mins")
        add(1, Form.ONE, true, "second sec"); add(1, Form.MANY, true, "seconds secs")
    }

    /** "وعشرين" becomes two words. "واحد" and "وحدة" are numbers of their own. */
    private fun words(text: String): List<String> = text.split(' ').flatMap { word ->
        val rest = word.drop(1)
        when {
            word == "و" -> listOf(AND)
            word.startsWith('و') && word !in arabic &&
                (rest in arabic || rest in teenStart || rest in arabicParts || units[rest]?.english == false) -> listOf(AND, rest)
            else -> listOf(word)
        }
    }

    /** [split]: "خمس عشرة" in two words. "خمس عشر دقايق" can also mean five or ten, so the unit must agree. */
    private class Number(val value: Int, val next: Int, val split: Boolean = false)

    private fun number(w: List<String>, at: Int): Number? {
        val word = w.getOrNull(at) ?: return null
        val after = w.getOrNull(at + 1)
        if (word.isNotEmpty() && word.all { it in '0'..'9' }) return if (word.length <= 5) Number(word.toInt(), at + 1) else null
        if (word == "hundred") return Number(100, at + 1)
        if (after == "hundred" && (word == "a" || word == "one")) return Number(100, at + 2)
        english[word]?.let { n ->
            val one = if (n >= 20) english[after]?.takeIf { it in 1..9 } else null
            return if (one == null) Number(n, at + 1) else Number(n + one, at + 2)
        }
        if (after == "عشر" || after == "عشره") teenStart[word]?.let { return Number(10 + it, at + 2, split = true) }
        val n = arabic[word] ?: return null
        val tens = if (n in 1..9 && after == AND) arabic[w.getOrNull(at + 2)]?.takeIf { it in 20..90 } else null
        return if (tens == null) Number(n, at + 1) else Number(n + tens, at + 3)
    }

    // ---- timers ----

    private val arabicTimer = Regex(
        "^(?:(?:حط|حطي|سو|سوي|شغل|ابدا|اضبط|ضع|اعمل|عطني|ممكن|ابغي|ابغا|ابي|اريد)(?: ?لي)? (?:ال)?(?:موقت|موقتا|تايمر)|موقت|تايمر|نبهني بعد|احسب) " +
            "(?:(?:لمده|مدته|علي|ل) )?(.+)$"
    )
    private val englishTimer = Regex(
        "^(?:(?:set|start|create|make|begin|run|give)(?: me)? (?:(?:a|the|my) )?|a )?(?:countdown timer|timer|countdown) (?:(?:for|of|to) )?(.+)$"
    )
    private val lengthFirst = Regex("^(?:(?:set|start|create|make|begin|run)(?: me)? )?(.+) timer$")

    private fun timer(text: String): Int? {
        val seconds = arabicTimer.find(text)?.groupValues?.get(1)?.let { joined(it, ::duration) }
            ?: englishTimer.find(text)?.groupValues?.get(1)?.let(::duration)
            // "a 10 minute timer" and "an hour timer": the article may or may not be the number.
            ?: lengthFirst.find(text)?.groupValues?.get(1)?.let { duration(it) ?: duration(it.removePrefix("a ").removePrefix("an ")) }
        return seconds?.takeIf { it in 1..MAX_TIMER }
    }

    /** "لخمس دقايق" joins the preposition to the number. */
    private fun <T> joined(text: String, read: (String) -> T?): T? =
        read(text) ?: if (text.startsWith('ل')) read(text.drop(1)) else null

    private val englishHalf = Regex("^(?:a )?half (?:an? )?(hour|minute)$")
    private val englishQuarter = Regex("^(?:a )?quarter (?:of an |of a |an )?hour$")
    private val threeQuarters = Regex("^(?:(?:three|3) quarters of an hour|(?:ثلاث|ثلاثه|3) ارباع (?:ال)?ساعه)$")

    /** Half or a quarter of one hour or minute, as the whole length. */
    private fun fraction(text: String): Int? {
        englishHalf.find(text)?.let { return if (it.groupValues[1] == "hour") HOUR / 2 else MINUTE / 2 }
        if (englishQuarter.matches(text)) return HOUR / 4
        if (threeQuarters.matches(text)) return HOUR / 4 * 3
        val part = arabicParts[text.substringBefore(' ')] ?: return null
        return when (text.substringAfter(' ', "")) {
            "ساعه" -> HOUR / part
            "دقيقه" -> MINUTE / part
            else -> null
        }
    }

    /** [closed]: nothing may follow. [counted]: said with a number, not "an hour" or "ساعة". */
    private class Part(val count: Int, val unit: Measure, val next: Int, val extra: Int = 0, val closed: Boolean = false, val counted: Boolean = true)

    private fun part(w: List<String>, at: Int): Part? {
        val word = w.getOrNull(at) ?: return null
        units[word]?.let { unit ->
            if (unit.english || unit.form == Form.MANY) return null
            if (unit.form == Form.TWO) return Part(2, unit, at + 1, counted = false)
            // "ساعة واحد وعشرين دقيقة" is unclear, so only the matching feminine form counts.
            if (w.getOrNull(at + 1) == "واحده" || w.getOrNull(at + 1) == "وحده") return Part(1, unit, at + 2, counted = false)
            // "مؤقت ثانية" can also mean another timer.
            return if (unit.seconds == 1) null else Part(1, unit, at + 1, counted = false)
        }
        if (word == "a" || word == "an") units[w.getOrNull(at + 1)]?.let { unit ->
            return if (unit.english && unit.form == Form.ONE && unit.seconds > 1) Part(1, unit, at + 2, counted = false) else null
        }
        val n = number(w, at) ?: return null
        if (n.value < 1) return null
        // "two and a half hours"
        if (w.getOrNull(n.next) == AND && w.getOrNull(n.next + 1) == "a") {
            val part = englishParts[w.getOrNull(n.next + 2)] ?: return null
            val unit = units[w.getOrNull(n.next + 3)]?.takeIf { it.english && it.seconds > 1 } ?: return null
            return Part(n.value, unit, n.next + 4, extra = unit.seconds / part, closed = true)
        }
        val unit = units[w.getOrNull(n.next)]?.takeIf { it.form != Form.TWO } ?: return null
        if (n.split && unit.form != Form.ONE) return null
        return Part(n.value, unit, n.next + 1)
    }

    /** "ونص", "and a quarter" or "إلا ربع" after one length, up to the end of the sentence. */
    private fun ending(rest: List<String>, unit: Measure): Int? {
        if (unit.seconds == 1) return null
        val part = when {
            rest.size == 2 && rest[0] == AND -> arabicParts[rest[1]]
            rest.size == 3 && rest[0] == AND && rest[1] == "a" -> englishParts[rest[2]]
            rest.size == 2 && rest[0] == "الا" && unit.seconds == HOUR -> arabicParts[rest[1]]?.takeIf { it > 2 }?.let { -it }
            else -> null
        } ?: return null
        return unit.seconds / part
    }

    private fun duration(text: String): Int? {
        fraction(text)?.let { return it }
        val w = words(text)
        var total = 0
        var at = 0
        var last: Part? = null
        while (true) {
            val part = part(w, at) ?: return null
            // An hour, then minutes, then seconds. Two lengths of one kind are a correction or a range.
            if (last != null && (part.unit.seconds >= last.unit.seconds || part.count >= 60 || part.closed)) return null
            total += part.count * part.unit.seconds + part.extra
            at = part.next
            if (at == w.size) return total
            if (part.closed) return null
            if (last == null) ending(w.subList(at, w.size), part.unit)?.let { return total + it }
            // "1 hour 20 minutes" is normal English. Elsewhere two lengths side by side may be a correction.
            if (w[at] == AND) at++ else if (!part.unit.english || !part.counted) return null
            last = part
        }
    }

    private val clockStart = Regex("^(?:(?:حط|سو|اضبط|شغل|ضع|ابدا|عطني|ابي|ابغي|ابغا|اريد) (?:ال)?(?:موقت|تايمر|منبه)|موقت|تايمر|صحني|قومني|نبهني(?: بعد)?|" +
        "(?:(?:set|start|create|make|give)(?: me)? )?(?:an? |the )?(?:timer|alarm)|wake me(?: up)?)(?= |$)")
    private val between = setOf(AND, "علي", "الساعه", "للساعه", "ساعه", "لمده", "ل", "الا", "a", "an", "for", "at", "to")

    /** The beginning of a timer or an alarm with nothing but numbers so far, so the rest of its time is likely still to come. */
    fun begins(key: String): Boolean {
        val text = fold(PlainRequest.of(key))
        val head = clockStart.find(text) ?: return false
        return words(text.substring(head.range.last + 1).trim()).filter { it.isNotEmpty() }.all { it in between || isNumber(it) || it in arabicParts || it in englishParts || it in units || it.all { c -> c in '0'..'9' || c == ':' } }
    }

    // ---- alarms ----

    private val arabicAlarm = Regex("^(?:(?:حط|سو|اضبط|شغل|ابي|ابغي|ابغا|اريد) (?:ال)?منبه|(?:صحني|قومني|نبهني))(?: (?:علي|ل))? (?:(?:ال|لل)?ساعه )?(.+?) (?:في |ب)?(\\p{L}+)$")
    private val englishAlarm = Regex("^(?:(?:(?:set|create|make)(?: me)? )?(?:an |the )?alarm (?:for|at)|wake me(?: up)? at) (.+?) ?(am|a\\.m|pm|p\\.m|in the morning|in the afternoon|in the evening|at night)$")
    /** Speech recognizers also write "6 30". */
    private val clock = Regex("([0-9]{1,2})[: ]([0-9]{2})")

    /** The hours from 1 to 12 that go with these words, as the hour of the day. */
    private fun hour(h: Int, part: String): Int? = when (part) {
        "الصبح", "صباحا", "الصباح", "لصبح", "in the morning" -> h.takeIf { it in 1..11 }
        "الفجر" -> h.takeIf { it in 3..6 }
        "الظهر" -> if (h in 11..12) h else (h + 12).takeIf { h in 1..3 }
        "العصر" -> (h + 12).takeIf { h in 3..5 }
        "المغرب" -> (h + 12).takeIf { h in 5..7 }
        "العشا", "العشاء" -> (h + 12).takeIf { h in 7..9 }
        "المسا", "المساء", "مساء", "in the evening" -> (h + 12).takeIf { h in 4..11 }
        "الليل", "ليلا", "لليل", "at night" -> if (h == 12) 0 else if (h in 1..3) h else (h + 12).takeIf { h in 7..11 }
        "in the afternoon" -> if (h == 12) 12 else (h + 12).takeIf { h in 1..6 }
        "am", "a.m" -> (h % 12).takeIf { h in 1..12 }
        "pm", "p.m" -> (h % 12 + 12).takeIf { h in 1..12 }
        else -> null
    }

    private fun alarm(text: String): String? {
        val (time, part) = (arabicAlarm.matchEntire(text) ?: englishAlarm.matchEntire(text))?.destructured ?: return null
        val (h, m) = clock.matchEntire(time)?.destructured?.let { (h, m) -> h.toInt() to m.toInt() } ?: spoken(time) ?: return null
        val at = (hour(h, part) ?: return null) * MINUTE + m
        // "الا ربع" is below zero.
        return if (m !in -59..59) null else "%02d:%02d".format(java.util.Locale.ROOT, (at + 1440) % 1440 / 60, (at + 1440) % 60)
    }

    /** "ست ونص", "ثمان الا ربع", "خمس وعشر دقايق" and "seven thirty" as an hour and the minutes after it, which can be below zero. */
    private fun spoken(text: String): Pair<Int, Int>? {
        val w = words(text)
        val h = number(w, 0)?.takeIf { it.value in 1..12 } ?: return null
        val rest = w.drop(h.next)
        if (rest.isEmpty()) return h.value to 0
        val less = rest[0] == "الا"
        if (!less && rest[0] != AND) return number(rest, 0)?.takeIf { it.next == rest.size && it.value in 10..59 && h.next == 1 && w[0] in english }?.let { h.value to it.value }
        val part = rest.drop(1)
        val minutes = part.singleOrNull()?.let(arabicParts::get)?.let { MINUTE / it }
            ?: number(part, 0)?.takeIf { n -> n.value in 1..59 && (n.next == part.size || n.next == part.size - 1 && units[part.last()]?.seconds == MINUTE) }?.value ?: return null
        return h.value to if (less) -minutes else minutes
    }

    // ---- volume ----

    private val arabicVolume = Regex(
        // "ارفع الصوت عشرين بالميه" may mean by so much, so these verbs need their "to".
        "^(?:(?:(?:خل|خلي|حط|حطي|اضبط|اجعل|ضع|ابي|ابغي|ابغا)(?: لي)? )?(?:الصوت|مستوي الصوت|صوت الجوال) |(?:ارفع|عل|زد|نزل|قصر|اخفض|وطي|خفف|قلل) (?:الصوت|صوت الجوال) (?=(?:علي|الي|ل) ))(.+)$"
    )
    private val englishVolume = Regex("^(?:(?:set|put|turn|change) )?(?:(?:the|my) )?(?:(?:media|phone) )?volume (?:(?:to|at) )?(.+)$")
    private val arabicTo = Regex("^(?:علي|الي|عند|ع|ل) ")
    private val full = Regex(
        "^(?:(?:ارفع|علي|عل|زد) (?:الصوت|صوت الجوال) (?:كامل|للاخر|عالاخر|ل(?:اخر|اعلي) شي|(?:علي|الي) (?:الاخر|اخر شي|اعلي شي))|" +
            "(?:max|maximum|full) volume|(?:turn (?:the )?)?volume all the way up|turn (?:up the volume|the volume up) all the way)$"
    )
    private val levels = mapOf(
        "النص" to 50, "نص" to 50, "النصف" to 50, "نصف" to 50, "للنص" to 50, "عالنص" to 50, "half" to 50, "halfway" to 50,
        "كامل" to 100, "الكامل" to 100, "الاخر" to 100, "اخر شي" to 100, "للاخر" to 100, "عالاخر" to 100, "اعلي شي" to 100,
        "اعلي مستوي" to 100, "max" to 100, "the max" to 100, "maximum" to 100, "the maximum" to 100, "full" to 100,
    )
    private val percent = Regex(" ?(?:%|percent|per cent|(?:ب|في )ال(?:ميه|مايه))$")

    private fun volume(text: String): Int? {
        if (full.matches(text)) return 100
        val rest = arabicVolume.find(text)?.groupValues?.get(1)?.replace(arabicTo, "")
            ?: englishVolume.find(text)?.groupValues?.get(1) ?: return null
        return percent(rest)
    }

    /** "40%", "النص" or "max" as the rest of a sentence about a level. */
    internal fun percent(rest: String): Int? = levels[rest] ?: joined(rest, ::level)

    private fun level(text: String): Int? {
        // Right-to-left text can carry the sign on either side.
        val bare = if (text.startsWith('%')) text.drop(1).trim() else text.replace(percent, "")
        val w = words(bare)
        val n = number(w, 0)?.takeIf { it.next == w.size }?.value ?: return null
        // "Volume 5" may be a step out of 10 or 15. Only a percentage is clear.
        return n.takeIf { it in 0..100 && (it == 0 || it > 10 || bare != text) }
    }
}
