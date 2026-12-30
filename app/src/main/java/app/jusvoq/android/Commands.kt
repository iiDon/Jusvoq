package app.jusvoq.android

/**
 * The line language for the phone. One command per line, every
 * place is an element (#12), a visible text (@"Send") or X Y on a 0-1000 grid.
 */
sealed interface Target {
    data class Ref(val id: Int) : Target
    data class Named(val text: String) : Target
    data class At(val x: Int, val y: Int) : Target
}

/** One drawing on the overlay. [places] holds its anchor points, [nums] sizes or relative pen moves. */
data class Ink(
    val shape: String,
    val places: List<Target> = emptyList(),
    val nums: List<Int> = emptyList(),
    val text: String = "",
    val id: String = "",
    val color: Int = ORANGE,
    val keep: Boolean = false,
    val width: Int = 0,
    val speed: Int = 700,
    val straight: Boolean = false,
    /** Mark only the picture inside the element. */
    val icon: Boolean = false,
) {
    companion object { const val ORANGE = InkColors.ORANGE }
}

data class Command(
    val verb: String,
    val target: Target? = null,
    val to: Target? = null,
    val text: String = "",
    val enter: Boolean = false,
    val ms: Long = 0,
    val ink: Ink? = null,
    /** The app of a search, or how to travel on a route. */
    val with: String = "",
    /** The one app a setting or a Settings page is about. */
    val app: String = "",
) {
    /** Changes something on the phone. Guide mode refuses these. */
    val acts get() = verb in Lines.ACTING

    // Only commands that can interact with Jusvoq's own controls need a window walk.
    internal inline fun blockedByPrivateScreen(isPrivate: () -> Boolean): Boolean = when (verb) {
        "click", "hold", "type", "drag", "scroll", "set", "do" -> isPrivate()
        "press" -> text == "enter" && isPrivate()
        else -> false
    }
}

class BadLine(message: String) : Exception(message)

object Lines {
    // "dial" and "chat" come only from [ContactLookup]. [parse] does not know them, so no model can write them.
    val ACTING = setOf("settings", "open", "link", "click", "hold", "type", "press", "scroll", "drag", "alarm", "timer", "set", "do",
        "torch", "volume", "media", "search", "route", "switch", "dial", "chat")
    val KEYS = setOf(
        "back", "home", "recents", "notifications", "quick_settings", "enter", "lock", "power_menu", "screenshot",
        "volume_up", "volume_down", "close_shade",
    )
    val MEDIA = setOf("play", "pause", "next", "previous")
    val SETTINGS = setOf(
        "home", "about", "wifi", "bluetooth", "display", "sound", "apps", "battery", "battery_saver",
        "language", "notifications", "accessibility", "storage", "date_time",
        "location", "default_apps", "network", "keyboard", "alarms", "timers", "data_usage", "vpn", "cast",
    )
    /** Pages about one app, which must be named. */
    val APP_SETTINGS = setOf("app_info", "app_notifications", "app_language")
    private val DIRECTIONS = setOf("up", "down", "left", "right")
    private val SHAPES = setOf(
        "box", "circle", "ellipse", "line", "arrow", "stroke", "step", "label", "card", "text", "pen", "marker",
        "erase", "clear", "answer",
    )
    private val ALIASES = mapOf(
        "tap" to "click", "long_press" to "hold", "key" to "press", "highlight" to "box", "rect" to "box", "point" to "label",
        "badge" to "step", "oval" to "ellipse", "highlighter" to "marker", "callout" to "card", "swipe" to "drag",
    )
    private val COLORS = InkColors.named
    private val SPEEDS = mapOf("slow" to 300, "normal" to 700, "fast" to 1600)

    // A drawing that asks for a password or code could pass for a system prompt.
    private val asksSecret = Regex(
        "(?:enter|type|give|send|share|tell|write|confirm|say|what(?:'s| is))\\b[^.\\n]{0,30}?\\b(?:password|passcode|pin|(?:verification|security|one[- ]time|login|sms) code)" +
            "|(?:ادخل|أدخل|اكتب|أعطني|عطني|ارسل|أرسل|قل)[^.\\n]{0,30}?(?:كلمة (?:ال)?(?:مرور|سر)|الرقم السري|رمز التحقق)",
        RegexOption.IGNORE_CASE,
    )
    fun requestsSecret(text: String) = asksSecret.containsMatchIn(text)
    private val token = Regex("""@?"(?:[^"\\]|\\.)*"|[^\s,"]+""")

    private fun tokens(s: String): List<String> {
        val t = if ('"' in s) s else s.replace('“', '"').replace('”', '"')
        if (Regex("""(?<!\\)"""").findAll(t).count() % 2 != 0) throw BadLine("a quote is not closed")
        return token.findAll(t).map { it.value }.toList()
    }

    private fun quoted(t: String) = t.length >= 2 && t.startsWith('"') && t.endsWith('"')

    private fun unquote(t: String): String {
        val out = StringBuilder()
        var i = 1
        while (i < t.length - 1) {
            val c = t[i]
            if (c == '\\' && i + 1 < t.length - 1) {
                i++
                out.append(if (t[i] == 'n') '\n' else t[i])
            } else out.append(c)
            i++
        }
        return out.toString()
    }

    private fun ref(t: String): Target? = when {
        t.startsWith("@\"") -> Target.Named(unquote(t.drop(1)))
        t.startsWith("#") -> t.drop(1).toIntOrNull()?.let { Target.Ref(it) }
        else -> null
    }

    private fun num(t: String): Int? = t.toDoubleOrNull()?.takeIf { it in -10000.0..10000.0 }?.let { Math.round(it).toInt() }

    private fun at(x: Int, y: Int): Target.At {
        if (x !in 0..1000 || y !in 0..1000) throw BadLine("$x $y is outside the 0-1000 screen")
        return Target.At(x, y)
    }

    /** Reads one place from the front of [q], or null when there is none. */
    private fun place(q: ArrayDeque<String>): Target? {
        val first = q.firstOrNull() ?: return null
        ref(first)?.let { q.removeFirst(); return it }
        val x = num(first) ?: return null
        val y = q.getOrNull(1)?.let(::num) ?: return null
        q.removeFirst()
        q.removeFirst()
        return at(x, y)
    }

    /** Like [place], for commands that need a real element and never a bare point. */
    private fun element(q: ArrayDeque<String>): Target? = q.firstOrNull()?.let(::ref)?.also { q.removeFirst() }

    /** 40, 40% or ٤٠٪ */
    private fun percent(t: String): Int? = t.trimEnd('%', '٪')
        .map { if (it.isDigit()) '0' + it.digitToInt() else it }.joinToString("").toIntOrNull()?.takeIf { it in 0..100 }

    private fun phrase(text: String) = AppLinks.clean(text).takeIf { it.length in 1..AppLinks.MAX_WORDS }

    fun parse(raw: String): Command {
        val line = raw.trim().trim('`').removePrefix("- ").trim()
        val word = line.substringBefore(' ').lowercase()
        val verb = ALIASES[word] ?: word
        val q = ArrayDeque(tokens(line.substringAfter(' ', "")))
        if (verb in SHAPES) return Command("draw", ink = ink(verb, q))
        fun need(what: String): Nothing = throw BadLine("$verb needs $what")
        fun text(): String? = q.firstOrNull()?.takeIf(::quoted)?.let { q.removeFirst(); unquote(it) }
        fun name(): String? = text()?.trim()?.takeIf { it.length in 1..AppLinks.MAX_WORDS }
        val c = when (verb) {
            "open", "link", "say", "note", "done" -> {
                // An unquoted name is clear enough: open WhatsApp
                val t = text() ?: q.joinToString(" ").also { q.clear() }
                if (t.isBlank() && verb != "done") need("\"text\"")
                Command(verb, text = t)
            }
            "search" -> {
                // search YouTube "words" is clear enough without the first quotes.
                val app = text() ?: generateSequence { q.firstOrNull()?.takeIf { !quoted(it) }?.also { q.removeFirst() } }.joinToString(" ")
                val words = text() ?: need("\"App\" and \"words\"")
                if (app.isBlank()) need("\"App\" and \"words\"")
                Command(verb, text = phrase(words) ?: need("words, at most ${AppLinks.MAX_WORDS} characters"), with = app.trim())
            }
            "route" -> {
                val place = text()?.let(::phrase) ?: need("\"place\", at most ${AppLinks.MAX_WORDS} characters")
                val by = q.removeFirstOrNull()?.lowercase().orEmpty()
                if (by !in setOf("", "drive", "walk")) need("drive, walk or nothing after the place")
                Command(verb, text = place, with = by)
            }
            "settings" -> {
                val page = q.removeFirstOrNull()?.lowercase() ?: "home"
                if (page !in SETTINGS && page !in APP_SETTINGS) need("one of: ${SETTINGS.joinToString()}")
                Command(verb, text = page, app = if (page in APP_SETTINGS) name() ?: need("$page and an \"App\"") else "")
            }
            "switch" -> {
                val what = q.removeFirstOrNull()?.lowercase().orEmpty()
                val app = if (what == Way.NOTIFICATIONS.key) name() ?: need("notifications \"App\" on or off") else ""
                val state = q.removeFirstOrNull()?.lowercase().orEmpty()
                val known = when (what) {
                    Ways.RINGER -> state.takeIf { it in Ways.RINGS }
                    Ways.BRIGHTNESS -> state.takeIf { it == "up" || it == "down" } ?: percent(state)?.toString()
                    else -> state.takeIf { Way.of(what) != null && (it == "on" || it == "off") }
                } ?: need("one of: ${Way.entries.joinToString { it.key }} and on or off, ${Ways.RINGER} and ${Ways.RINGS.joinToString("|")}, or ${Ways.BRIGHTNESS} and a percentage, up or down")
                Command(verb, text = known, with = what, app = app)
            }
            "click", "hold" -> Command(verb, target = place(q) ?: need("""#N, @"text" or X Y"""))
            "type" -> {
                val t = place(q)
                val s = text() ?: need("\"text\"")
                val enter = q.firstOrNull() == "enter"
                if (enter) q.removeFirst()
                Command(verb, target = t, text = s, enter = enter)
            }
            "press" -> {
                val k = q.removeFirstOrNull()?.lowercase()
                if (k !in KEYS) need("one of: ${KEYS.joinToString(", ")}")
                Command(verb, text = k!!)
            }
            "scroll" -> if (q.firstOrNull()?.lowercase() == "to") {
                // Brings something the page already holds onto the screen, without paging.
                q.removeFirst()
                Command(verb, target = element(q) ?: need("""to #N or to @"text""""), text = "to")
            } else {
                val d = q.firstOrNull()?.lowercase()?.takeIf { it in DIRECTIONS }?.also { q.removeFirst() }
                val t = place(q)
                val d2 = d ?: q.removeFirstOrNull()?.lowercase() ?: "down"
                if (d2 !in DIRECTIONS) need("a valid direction")
                Command(verb, target = t, text = d2)
            }
            "alarm" -> {
                val (h, m) = Regex("(\\d{1,2}):(\\d{2})").matchEntire(q.removeFirstOrNull().orEmpty())?.destructured ?: need("a 24-hour time like 07:30")
                if (h.toInt() > 23 || m.toInt() > 59) need("a 24-hour time like 07:30")
                Command(verb, text = text().orEmpty(), ms = h.toLong() * 60 + m.toLong())
            }
            "timer" -> {
                // Not [num]: its limit is made for places on the screen and would stop at 10,000 seconds.
                val s = q.removeFirstOrNull()?.toDoubleOrNull()?.let(Math::round)?.takeIf { it in 1..86_400 } ?: need("a number of seconds")
                Command(verb, text = text().orEmpty(), ms = s)
            }
            "set" -> {
                val t = element(q) ?: need("a slider (#N) and a percentage")
                val p = q.removeFirstOrNull()?.let(::percent) ?: need("a percentage from 0 to 100")
                Command(verb, target = t, text = p.toString())
            }
            "torch" -> {
                val state = q.removeFirstOrNull()?.lowercase()
                if (state != "on" && state != "off") need("on or off")
                Command(verb, text = state)
            }
            "volume" -> {
                val level = q.removeFirstOrNull()?.lowercase().orEmpty()
                Command(verb, text = if (level == "mute" || level == "unmute") level
                    else percent(level)?.toString() ?: need("a percentage from 0 to 100, mute or unmute"))
            }
            "media" -> {
                val key = q.removeFirstOrNull()?.lowercase()
                if (key !in MEDIA) need("one of: ${MEDIA.joinToString()}")
                Command(verb, text = key!!)
            }
            "do" -> {
                val t = element(q) ?: need("#N and the name of its action")
                val name = text() ?: q.joinToString(" ").also { q.clear() }
                if (name.isBlank()) need("the name of its action")
                Command(verb, target = t, text = name)
            }
            "drag" -> Command(verb, target = place(q) ?: need("two places"), to = place(q) ?: need("two places"))
            "wait" -> Command(verb, ms = (q.removeFirstOrNull()?.let(::num) ?: 500).toLong().coerceIn(0, 10_000))
            else -> throw BadLine("unknown command '$word'")
        }
        if (q.isNotEmpty()) throw BadLine("did not understand '${q.joinToString(" ")}'")
        return c
    }

    private fun ink(shape: String, q: ArrayDeque<String>): Ink {
        fun need(what: String): Nothing = throw BadLine("$shape needs $what")
        val places = ArrayList<Target>()
        val nums = ArrayList<Int>()
        fun onePlace() { places += place(q) ?: need("""#N, @"text" or X Y""") }
        fun allNums() { while (true) nums += num(q.firstOrNull() ?: break)?.also { q.removeFirst() } ?: break }
        when (shape) {
            "box", "ellipse" -> {
                onePlace()
                allNums()
                if (places[0] is Target.At) {
                    if (nums.size != 2 || nums.any { it <= 0 }) need("X Y W H or #N")
                } else nums.clear()
            }
            "circle" -> {
                onePlace()
                allNums()
                if (nums.size > 1 || nums.any { it <= 0 }) need("X Y R or #N")
            }
            "line" -> { onePlace(); onePlace() }
            "arrow" -> {
                onePlace()
                val end = place(q)
                if (end != null) places += end else if (places[0] is Target.At) need("""X1 Y1 X2 Y2, X Y @"text" or #N""")
            }
            "step" -> {
                val k = q.removeFirstOrNull()?.let(::num)?.takeIf { it in 1..99 } ?: need("a number, then a place")
                nums += k
                onePlace()
            }
            "label", "card", "text" -> onePlace()
            "stroke" -> {
                while (true) places += place(q) ?: break
                if (places.size !in 2..48) need("2-48 points")
            }
            "pen", "marker" -> {
                onePlace()
                allNums()
                if (nums.isEmpty() || nums.size % 2 != 0 || nums.size > 128) need("X Y then pairs of moves DX DY")
            }
            "erase" -> if (q.firstOrNull()?.let(::num) != null) {
                allNums()
                if (nums.size != 4) need("@id or X Y W H")
            }
            "answer" -> place(q) // a place is accepted, the card finds its own spot
        }
        var text = ""
        if (shape == "answer" && q.isNotEmpty() && !quoted(q.first())) {
            text = q.joinToString(" ")
            q.clear()
        } else q.firstOrNull(::quoted)?.let { q.remove(it); text = unquote(it).trim() } // before or after the options
        if (shape in setOf("label", "card", "text", "answer") && text.isEmpty()) need("\"text\"")
        if (text.length > (if (shape == "answer") 4000 else if (shape == "card") 600 else 120)) throw BadLine("$shape text is too long")
        if (requestsSecret(text)) throw BadLine("drawings may not ask for a password or code")
        var ink = Ink(shape, places, nums, text)
        for (o in q) {
            val key = o.substringBefore('=').lowercase()
            val value = o.substringAfter('=', "")
            ink = when {
                o.startsWith("@") -> ink.copy(id = o.drop(1))
                key == "id" -> ink.copy(id = value)
                key == "keep" -> ink.copy(keep = true)
                key == "icon" -> ink.copy(icon = true)
                key == "straight" -> ink.copy(straight = true)
                key in COLORS && value.isEmpty() -> ink.copy(color = COLORS.getValue(key))
                key == "color" -> ink.copy(color = color(value))
                key == "width" -> ink.copy(width = num(value)?.coerceIn(1, 24) ?: throw BadLine("width must be 1-24"))
                key == "speed" -> ink.copy(speed = (SPEEDS[value] ?: num(value) ?: 700).coerceIn(50, 4000))
                else -> throw BadLine("unknown $shape option '$o'")
            }
        }
        if (shape == "erase" && ink.id.isEmpty() && nums.isEmpty()) need("@id or X Y W H")
        return ink
    }

    private fun color(v: String): Int = COLORS[v.lowercase()]
        ?: v.takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }?.let { (0xFF000000 or it.drop(1).toLong(16)).toInt() }
        ?: throw BadLine("unknown color '$v'")
}
