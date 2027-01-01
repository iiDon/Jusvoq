package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** When a chat step needs a picture of the screen. Without a reason the elements as text are enough, and much faster. */
internal object PictureRule {
    /** Stands under a list of elements that does not name everything on the screen. App text can never start a line like this. */
    const val GAPS = "(some things on this screen are not in this list)"

    /** One listed element without Android types. [pressable]: something a person would press, not a list or a field. */
    class Part(val label: String, val pressable: Boolean, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun holds(o: Part) = o !== this && (o.left + o.right) / 2 in left..right && (o.top + o.bottom) / 2 in top..bottom
    }

    private val drawing = Regex("(?:WebView|SurfaceView|TextureView|VideoView|MapView|PreviewView)$")

    // One of these with nothing in it is only an empty place.
    private val box = Regex("(?:Layout|ViewGroup|ScrollView|RecyclerView|ListView|GridView)$")

    /**
     * Content the list cannot describe: a page, map, game, camera or video, or a large image or drawing without words.
     * [share] is its part of the screen. [leaf]: it matters for accessibility and holds nothing else.
     */
    fun drawn(className: String, label: String, leaf: Boolean, share: Float): Boolean =
        share >= 0.2f && (drawing.containsMatchIn(className) || label.isEmpty() && leaf && !box.containsMatchIn(className))

    /** Something drawn, or several controls whose purpose no word tells. A plain frame around named things does not count. */
    fun gaps(parts: List<Part>, drawn: Boolean): Boolean {
        if (drawn) return true
        val named = parts.filter { it.label.isNotBlank() }
        val pressable = parts.filter { it.pressable }
        val blank = pressable.filter { p -> p.label.isBlank() && named.none(p::holds) }
        // A box and the button in it are one thing without words. The tree lists the box first.
        val nameless = blank.withIndex().count { (i, p) -> blank.drop(i + 1).none(p::holds) }
        return nameless >= 3 || nameless > 0 && nameless * 4 >= pressable.size
    }

    private val row = Regex("""^#\d+ [a-z-]+ "[^"\s]""")

    /** True when [screen], as the model reads it, does not say enough. That includes a hidden or still empty page. */
    fun poor(screen: String): Boolean {
        val lines = screen.lines()
        return GAPS in lines || lines.count(row::containsMatchIn) < 3
    }

    private val looks = Regex(
        "(?<![\\p{L}\\p{N}])(?:" +
            "colou?r(?:s|ed)?|icons?|logos?|symbols?|pictures?|photos?|images?|pics?|draw(?:ing)?|circle|charts?|graphs?|diagrams?|maps?|" +
            "look(?:s|ing)? like|looking at|describe|you see|(?:what(?:'s|’s| is)) (?:this|that|(?:on|in) (?:my |the |this )?(?:screen|picture))|" +
            "[وفبلك]?(?:ال|لل)?(?:لون\\p{L}{0,3}|الوان\\p{L}{0,3}|ايقون\\p{L}{0,3}|صور\\p{L}{0,3}|شكل\\p{L}{0,3}|شعار\\p{L}{0,3}|رمز|رسم\\p{L}{0,3}|خريطه|خرايط)|" +
            "ارسم\\p{L}{0,3}|تشوف\\p{L}{0,3}|شايف\\p{L}{0,3}|قدام(?:ي|ك)|اوصف\\p{L}{0,3}|(?:وش|ايش|شنو) (?:هذا|هذي|هذه|(?:في|ب)\\s?ال(?:شاشه|صوره)|(?:على|علي) الشاشه)" +
            ")(?![\\p{L}\\p{N}])")

    /** The user asks how something looks, what is shown, or for a drawing. */
    fun asks(words: String): Boolean = looks.containsMatchIn(Rules.norm(words))
}

/** How hard a chat step is. A request starts with little reasoning unless its words already show several parts. */
internal object Difficulty {
    private val quoted = Regex("\"[^\"]*\"|“[^”]*”|«[^»]*»")
    // "Then", a new sentence or clause, "and", and the Arabic "and" on a common request verb. Not every word that starts with و.
    private val joins = Regex(
        "(?:[,،;؛.!\\n]\\s*)?(?<![\\p{L}\\p{N}])(?:(?:and then|after that|then|and|و?(?:ثم|بعدين|بعدها|بعد (?:كذا|كذه|ذلك)))(?![\\p{L}\\p{N}])|و(?=(?:افتح|ارسل|رسل|شغل|ابحث|دور|روح|ادخل|اكتب|طف|حط|اضغط|اختر|اختار|قل|سو|اعمل|خل|غير|انسخ|احفظ|ارجع|شف|اقرا|قارن)\\p{L}{0,3}(?![\\p{L}\\p{N}])))" +
            "|[,،;؛]\\s*(?=\\S)|[.!\\n]\\s+(?=\\S)")
    private val compares = Regex(
        "(?<![\\p{L}\\p{N}])(?:compar(?:e|ing|ison)|versus|vs|cheap(?:er|est)|better|best|difference between|which one|" +
            "(?:ال)?(?:ارخص|اغلي|افضل|احسن|اقرب|مقارنه|فرق)|قارن\\p{L}{0,3}|اقل سعر)(?![\\p{L}\\p{N}])")

    private fun plain(words: String) = Rules.norm(words.replace(quoted, "x"))

    /** How many things the user asks for, at least one. Words to be written or sent do not count. */
    fun parts(words: String): Int = 1 + joins.findAll(plain(words).trim(' ', '.', '!', ',', '،', '؟', '?')).count()

    fun hard(words: String): Boolean = parts(words) >= 3 || compares.containsMatchIn(plain(words))
}

/** Android can accept a press and ignore it, so a press alone is no proof. */
internal object PressReceipt {
    const val UNCHANGED = ", but nothing on the screen changed. Check before you report it, and do not repeat it blindly"

    /** [before] and [after]: the screen's fingerprints, null while it could not be read. */
    fun of(done: String, before: Int?, after: Int?) = if (before != null && before == after) done + UNCHANGED else done
}

/** What the results of one model reply say about the next step. */
internal object StepResult {
    private val decided = Regex("the user (?:refused|cancelled)|declined|unlock the (?:device|phone)|only the user can tap", RegexOption.IGNORE_CASE)

    /** The step failed, was stale or found nothing. The user's own no is an answer and needs no second thought. */
    fun missed(result: JSONObject): Boolean =
        !result.optBoolean("found", true) || !result.optBoolean("ok") && !decided.containsMatchIn(result.optString("error"))

    /**
     * What to say when one command was the whole request and the app itself confirmed it, or null when the model must look.
     * [line] is that command, [before] and [result] the screens around it. An opened app or page is its own answer.
     */
    fun closing(line: String, result: JSONObject, before: String, english: Boolean, silent: String): String? {
        if (!result.optBoolean("ok")) return null
        val receipt = result.optJSONArray("done")?.takeIf { it.length() == 1 }?.optString(0) ?: return null
        val after = result.optString("screen")
        val command = try { Lines.parse(line) } catch (_: BadLine) { return null }
        val readable = !PictureRule.poor(after)
        val app = after.lineSequence().firstOrNull { it.startsWith("app: ") }?.removePrefix("app: ").orEmpty()
        return when (command.verb) {
            // The launch already checked that the app is in front. A permission question there still needs the user.
            "open" -> silent.takeIf { readable && receipt.startsWith("opened ") && !isController(app) }
            // The launch only requests the page, so a Settings page must have replaced what was there.
            "settings" -> silent.takeIf { readable && after != before && "settings" in app }
            // Read back from Android. A search or a route whose words are not on the page yet needs a look.
            "torch", "volume", "search", "route", "switch" -> LocalReply.done(line, receipt, english).takeIf { LocalReply.needed(line) && !AppLinks.unseen(receipt) }
            "click" -> (command.target as? Target.Ref)?.let { switched(it.id, before, after, english) }
            else -> null
        }
    }

    /** These leave the page where it is. */
    private val still = setOf("torch", "volume", "wait")

    /**
     * The same for several [lines], in the order they ran with one receipt each: every one of them must be proved by itself, as if it
     * were alone. The words of all of them are said. A Settings page is only proved when nothing before it can have opened a page.
     */
    fun closing(lines: List<String>, receipts: List<String>, result: JSONObject, before: String, english: Boolean, silent: String): String? {
        if (lines.isEmpty() || lines.size != receipts.size || !result.optBoolean("ok")) return null
        val verbs = lines.map { try { Lines.parse(it).verb } catch (_: BadLine) { return null } }
        if (verbs.indexOf("settings").let { it >= 0 && (it < verbs.lastIndex || verbs.take(it).any { v -> v !in still }) }) return null
        val said = lines.indices.filter { verbs[it] != "wait" }.map { i ->
            val alone = JSONObject().put("ok", true).put("done", JSONArray().put(receipts[i])).put("screen", result.optString("screen"))
            closing(lines[i], alone, before, english, silent) ?: return null
        }
        if (said.isEmpty()) return null
        return said.filter { it != silent }.distinct().joinToString(" ").ifEmpty { silent }
    }

    private val switch = Regex("""^#(\d+) switch "([^"]+)" (on|off)\b""", RegexOption.MULTILINE)
    private fun switches(screen: String) = switch.findAll(screen).map { it.destructured.let { (id, name, state) -> Triple(id, name.substringBefore(" · "), state) } }.toList()

    /**
     * The same switch, now in the other state. The rest of its row may change with it, and its number with that, so its title
     * must be the only one of its kind on both screens.
     */
    private fun switched(id: Int, before: String, after: String, english: Boolean): String? {
        if (before.lineSequence().first() != after.lineSequence().first()) return null // another app
        val old = switches(before)
        val (_, label, was) = old.singleOrNull { it.first == "$id" } ?: return null
        if (old.count { it.second == label } != 1) return null
        val state = switches(after).singleOrNull { it.second == label }?.third ?: return null
        if (was == state) return null
        val on = state == "on"
        return if (english) "$label is ${if (on) "on" else "off"}." else "$label: ${if (on) "شغال" else "مطفي"}."
    }
}
