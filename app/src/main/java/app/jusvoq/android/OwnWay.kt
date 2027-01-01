package app.jusvoq.android

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the user is: the package in front, the name of its page, the layout of that page and the tab that is selected in each bar.
 * All but the package are fingerprints, so no word of a page is kept. Null and a missing bar mean that it is not compared.
 */
internal data class WayProof(val app: String, val page: String?, val view: String? = null, val tabs: Map<Int, String> = emptyMap()) {
    /** [now] is the same place as this one. */
    fun fits(now: WayProof) = app == now.app && (page == null || page == now.page) && (view == null || view == now.view) && tabs.all { (bar, tab) -> now.tabs[bar] == tab }

    /** Anywhere in this app. */
    fun anywhere() = WayProof(app, null)

    /** What both runs had in common, or null when that is nothing. A name that changes by itself is content and proves nothing. */
    fun common(o: WayProof): WayProof? {
        if (this == o) return this
        if (app != o.app) return null
        val both = WayProof(app, page.takeIf { it == o.page }, view.takeIf { it == o.view }, tabs.filter { (bar, tab) -> o.tabs[bar] == tab })
        return both.takeIf { !it.page.isNullOrEmpty() || !it.view.isNullOrEmpty() || it.tabs.isNotEmpty() }
    }

    companion object {
        fun mark(text: String): String = if (text.isEmpty()) "" else java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}

/** What a way depends on. When any of it changes, the pages can look different and the model does the task again. */
internal data class WayPlace(val version: Long, val build: String, val language: String)

/**
 * One step the model did and the screen proved. [title]: a package for [Kind.OPEN], a page for [Kind.SETTINGS], else the exact title
 * of the control. [on]: the state a switch must have afterwards, so it had the other one before. [before] is null for the first step.
 * [bar]: the tabs a [Kind.TAB] is one of. [by]: what proved that a press opened something.
 */
internal data class OwnStep(val kind: Kind, val title: String, val before: WayProof?, val after: WayProof, val on: Boolean? = null,
    val bar: Int? = null, val by: By? = null) {
    enum class Kind { OPEN, SETTINGS, CLICK, SCROLL, SWITCH, TAB }
    enum class By { PAGE, VIEW, TAB }

    /** This step with only the proof that [o], the same step in another run, had as well. Null when it was another step or no proof is left. */
    fun common(o: OwnStep): OwnStep? {
        if (copy(before = null, after = o.after) != o.copy(before = null)) return null
        val end = after.common(o.after) ?: return null
        val start = if (before == null || o.before == null) (if (before == o.before) null else return null) else before.common(o.before) ?: return null
        val proved = when (by) { By.PAGE -> !end.page.isNullOrEmpty(); By.VIEW -> !end.view.isNullOrEmpty(); By.TAB -> end.tabs.isNotEmpty(); null -> true }
        return if (proved) copy(before = start, after = end) else null
    }
}

/** A sentence of the user and how it was done. It is used once the same steps worked twice. */
internal data class OwnWay(val key: String, val sentence: String, val place: WayPlace, val steps: List<OwnStep>, val runs: Int = 1,
    val missed: Int = 0, val learned: Long = 0, val used: Long = 0) {
    val app get() = steps.first().after.app
    val known get() = runs >= 2
}

/** Which words can stand for one fixed task. Every doubt says no, and then the model is asked as before. */
internal object WayWords {
    /** The whole sentence in one spelling. Two sentences are the same request only when this is equal. */
    fun key(text: String) = NumberRequest.fold(QuickRequest.polite(QuickRequest.normalized(text))).trim()

    private fun words(list: String) = "(?<![\\p{L}\\p{N}])(?:${list.trimIndent().replace("\n", "|").replace(Regex(" *\\| *"), "|")})(?![\\p{L}\\p{N}])"

    // Folded spellings, see [NumberRequest.fold].
    private val asks = Regex("[?؟]|" + words("""
        what|whats|where|wheres|how|why|when|which|who|whose|whether|هل|وش|ايش|شو|شنو|كيف|شلون|وين|اين|ليش|ليه|لماذا|متي|كم|مين|ماهو|ماهي|ما هو|ما هي""") +
        "|^(?:is|are|was|were|am|do|does|did|can|could|will|would|should|has|have|ما|من) ")
    /** Its answer is in words, or somebody's own words go in. */
    private val tells = Regex("^(?:" + words("""
        tell|read|check|say|explain|summarize|summarise|compare|describe|list|count|translate|remind|send|write|type|reply|message|text|post|comment|call|dial|search
        look|buy|pay|order|delete|remove|play|قل|قول|قولي|اقرا|اقري|شف|شوف|شوفي|شيك|لخص|اشرح|قارن|اوصف|احسب|عد|ترجم|ذكرني|ارسل|ارسلي|رسل|اكتب|اكتبي|رد|علق|انشر
        اتصل|دق|كلم|ابحث|دور|احذف|امسح|علمني|خبرني|اعطني|عطني|اطلب|اشتر|اشتري|ادفع|حول فلوس""") + ")")
    /** "شغل" also turns something on, so only what is played counts. */
    private val plays = Regex("^(?:(?:ممكن|ابيك|ابغاك) )?(?:ت?شغلي?|سمعني|سمعيني)(?: لي)? (?:.* )?(?:ال)?(?:" +
        "فيديو|فديو|فيديوهات|مقطع|مقاطع|اغنيه|اغاني|موسيقي|سوره|قران|نشيد|اناشيد|بودكاست|فلم|فيلم|مسلسل|حلقه|راديو|اذاعه)(?![\\p{L}\\p{N}])")
    /** What they mean depends on the moment. */
    private val relative = Regex(words("""
        this|that|these|those|it|its|them|they|him|her|his|their|here|there|again|same|another|other|else|next|previous|last|latest|recent|newest|first|second|third|fourth|fifth
        one|ones|before|after|back|now|today|tomorrow|yesterday|tonight|more|less|bigger|smaller|higher|lower|undo|instead|[0-9]+ ?(?:st|nd|rd|th)
        هذا|هذي|هذه|هذاك|هذيك|هذول|ذا|ذي|ذاك|ذيك|هنا|هناك|نفس|نفسه|نفسها|زي|مثل|قبل|بعد|كمان|برضو|ايضا|ثاني|ثانيه|(?:ال)?(?:اول|اولي|ثاني|ثانيه|ثالث|ثالثه|رابع|رابعه|خامس|خامسه)
        (?:ال)?(?:اخير|اخيره|تالي|تاليه|سابق|سابقه)|اخر|احدث|اللي|الحين|الان|ذحين|دحين|هالحين|اليوم|بكره|بكرا|غدا|امس|الليله|فيه|فيها|عليه|عليها|منه|منها|له|لها|لهم|اياه|اياها|اكثر|اقل|زياده|شوي
        (?:و?(?:افتح|شغل|طف|طفي|اطفي|سكر|قفل|اقفل|اضغط|ادخل|ور|وري|حط|خل|غير|فعل|عطل|شيل|حول|بدل|وقف|اغلق|رجع))(?:ه|ها|هم)"""))
    private val unsure = Regex(words("""
        if|until|unless|not|dont|don't|don’t|never|without|except|mean|meant|actually|sorry|wait|اذا|لو|لما|لين|لا|مو|مب|مش|بدون|الا|قصدي|اقصد|لحظه|اسف|او|or"""))
    /** Two things joined by the Arabic "and", which is written as a part of the next word. */
    private val joined = Regex(" و(?:ال\\p{L}{2,}|(?:افتح|ارسل|رسل|شغل|ابحث|دور|روح|ادخل|اكتب|طف|حط|اضغط|اختر|اختار|قل|قول|سو|اعمل|خل|غير|انسخ|احفظ|ارجع|شف|شوف|اقرا|قارن|سكر|اقفل|فعل|عطل|شيك)\\p{L}{0,3})(?![\\p{L}\\p{N}])")

    /** One complete request that means the same every time. */
    fun learnable(text: String): Boolean {
        val key = key(text)
        if (text.length > 128 || ' ' !in key || '…' in key || ".." in key || Difficulty.parts(text) > 1 || QuickRequest.interrupts(text)) return false
        val request = SpeechDraft.Prepared(text)
        if (request.stop || request.unfinished || request.repeat || request.question != null || request.pausedQuestion) return false
        return listOf(asks, tells, plays, relative, unsure, joined).none { it.containsMatchIn(key) }
    }

    private val never = Regex("^(?:" +
        "(?:(?:start|make|new|place|end|answer|decline|voice|video|audio|phone|group) )*(?:call|calling|dial|redial|hang up)|" +
        "play|pause|resume|stop|record|next|previous|shuffle|skip|" +
        "(?:(?:بدء|اجراء|انهاء|معاوده|رفض) )*(?:مكالمه|اتصال|الاتصال|اتصل)|تشغيل|ايقاف|استيناف|تسجيل|التالي|السابق|تخطي" +
        ")(?![\\p{L}\\p{N}])")
    private val callers = Regex("dialer|incallui|telecom|contacts")

    /** Calls and media: what such a button does depends on the moment, and a call reaches somebody. */
    fun never(title: String) = never.containsMatchIn(NumberRequest.fold(Titles.key(title)))
    fun calls(app: String) = callers.containsMatchIn(app)

    private val failed = Regex(words("""
        can't|can’t|cannot|couldn't|couldn’t|could not|unable|unfortunately|sorry|failed|didn't|didn’t|doesn't|doesn’t|won't|won’t|not found|not available|no longer|please|choose|need
        ما قدرت|ما اقدر|ما لقيت|ما حصلت|ما فيه|ما في|ما تغير|ما انفتح|تعذر|للاسف|اسف|لم|لا يمكن|غير متاح|غير موجود|اختر|اختار|اضغط|لازم|تحتاج|يحتاج"""))

    /** The reply only says that it is done. A failure, a question or a number the user did not say is an answer of its own. */
    fun finished(reply: String, sentence: String): Boolean {
        val said = NumberRequest.fold(Rules.norm(reply))
        val asked = key(sentence)
        return said.length <= 120 && '?' !in said && '؟' !in said && !failed.containsMatchIn(said) &&
            Regex("[0-9]+").findAll(said).all { it.value in asked }
    }

    private val wrong = Regex("^(?:(?:لا|هذا|هذي)[,،.]? ?)?(?:" +
        "(?:مو|مب|موب|مهو|ماهو|مش) (?:كذا|كذه|كذي|هذا|هذي|هذه|ذا|صح|(?:هذا |هذي )?اللي (?:ابغ|ابي|طلب|قلت)\\p{L}*)|غلط|خطا)(?![\\p{L}\\p{N}])|" +
        "^(?:no[,.]? ?)?(?:(?:that|this|it)(?:'s|’s|s| is| was) )?(?:not (?:that|this|it|right|what i (?:want|wanted|asked|meant|said))|wrong|incorrect)(?![\\p{L}\\p{N}])")

    /** The user rejects what was just done. */
    fun wrong(text: String) = wrong.containsMatchIn(key(text))
}

/** Where the ways are kept. The real one encrypts them. */
internal interface WayStore {
    fun read(): String?
    /** Null deletes everything. */
    fun write(text: String?)
}

/** The user's own ways. They never leave this class for a log, a prompt or the speed page. Any thread may call it. */
internal class WayBook(private val store: WayStore, private val now: () -> Long = System::currentTimeMillis) {
    private val ways = LinkedHashMap<String, OwnWay>()
    private var loaded = false
    private val shown = MutableStateFlow(emptyList<OwnWay>())
    /** Newest first. */
    val list: StateFlow<List<OwnWay>> get() = shown

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        runCatching { store.read()?.let(::read) }.getOrNull()?.forEach { ways[it.key] = it }
        publish()
    }

    /** Null until the same steps worked twice. */
    @Synchronized
    fun find(key: String): OwnWay? {
        load()
        return ways[key]?.takeIf { it.known }
    }

    /** One more run that worked. Other steps than last time start again at one. */
    @Synchronized
    fun add(way: OwnWay) {
        load()
        val old = ways[way.key]?.takeIf { it.place == way.place && it.steps.size == way.steps.size }
        val same = old?.steps?.zip(way.steps) { a, b -> a.common(b) }?.takeIf { null !in it }?.filterNotNull()
        ways[way.key] = way.copy(steps = same ?: way.steps, runs = if (same == null) 1 else 2, learned = old?.learned?.takeIf { same != null } ?: now(), used = now())
        while (ways.size > MOST) ways.remove(ways.values.minBy { it.used }.key)
        save()
    }

    @Synchronized
    fun worked(key: String) = change(key) { it.copy(missed = 0, used = now()) }

    /** The second time in a row it is forgotten. */
    @Synchronized
    fun missed(key: String) = change(key) { if (it.missed + 1 >= MISSES) null else it.copy(missed = it.missed + 1, used = now()) }

    @Synchronized
    fun remove(key: String) = change(key) { null }

    @Synchronized
    fun clear() {
        loaded = true
        ways.clear()
        save()
    }

    private fun change(key: String, to: (OwnWay) -> OwnWay?) {
        load()
        val way = ways[key] ?: return
        to(way).let { if (it == null) ways.remove(key) else ways[key] = it }
        save()
    }

    private fun publish() { shown.value = ways.values.sortedByDescending { it.used } }

    private fun save() {
        publish()
        // A full disk must not stop the call. What is in memory still counts.
        runCatching { store.write(if (ways.isEmpty()) null else text()) }
    }

    private fun json(p: WayProof) = JSONObject().put("app", p.app).putOpt("page", p.page).putOpt("view", p.view)
        .put("tabs", JSONObject().also { o -> p.tabs.forEach { (bar, tab) -> o.put("$bar", tab) } })
    private fun proof(o: JSONObject) = WayProof(o.getString("app"), o.opt("page") as? String, o.opt("view") as? String,
        o.getJSONObject("tabs").let { t -> t.keys().asSequence().associate { it.toInt() to t.getString(it) } })

    private fun text() = JSONArray(ways.values.map { w ->
        JSONObject().put("key", w.key).put("sentence", w.sentence).put("runs", w.runs).put("missed", w.missed).put("learned", w.learned).put("used", w.used)
            .put("version", w.place.version).put("build", w.place.build).put("language", w.place.language)
            .put("steps", JSONArray(w.steps.map { s ->
                JSONObject().put("kind", s.kind.name).put("title", s.title).put("after", json(s.after)).also { o ->
                    s.before?.let { o.put("before", json(it)) }
                    s.on?.let { o.put("on", it) }
                    s.bar?.let { o.put("bar", it) }
                    s.by?.let { o.put("by", it.name) }
                }
            }))
    }).toString()

    private fun read(text: String): List<OwnWay> = JSONArray(text).let { all ->
        List(all.length()) { all.getJSONObject(it) }.map { o ->
            val steps = o.getJSONArray("steps")
            OwnWay(o.getString("key"), o.getString("sentence"), WayPlace(o.getLong("version"), o.getString("build"), o.getString("language")),
                List(steps.length()) { steps.getJSONObject(it) }.map { s ->
                    OwnStep(OwnStep.Kind.valueOf(s.getString("kind")), s.getString("title"), s.optJSONObject("before")?.let(::proof), proof(s.getJSONObject("after")),
                        if (s.has("on")) s.getBoolean("on") else null, if (s.has("bar")) s.getInt("bar") else null,
                        if (s.has("by")) OwnStep.By.valueOf(s.getString("by")) else null)
                }, o.getInt("runs"), o.getInt("missed"), o.getLong("learned"), o.getLong("used"))
        }
    }

    companion object {
        const val MOST = 50
        const val MISSES = 2
        private var shared: WayBook? = null

        /** One per process, so deleting in Settings also reaches a running call. */
        fun of(context: Context): WayBook = synchronized(WayBook) {
            shared ?: WayBook(EncryptedFile(context.applicationContext, "ways.enc")).also { shared = it }
        }
    }
}

/** Next to [Memory], outside backups and encrypted with the same key. */
internal class EncryptedFile(context: Context, name: String) : WayStore {
    private val prefs = Prefs(context)
    private val file by lazy { AtomicFile(File(File(context.noBackupFilesDir, "sessions"), name)) }

    override fun read() = if (file.baseFile.exists()) prefs.decrypt(String(file.readFully())) else null

    override fun write(text: String?) {
        if (text == null) return file.delete()
        file.baseFile.parentFile?.mkdirs()
        val out = file.startWrite()
        try { out.write(prefs.encrypt(text).toByteArray()); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
    }
}
