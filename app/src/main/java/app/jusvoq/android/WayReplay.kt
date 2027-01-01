package app.jusvoq.android

/** The phone's side of a repeated way. Every function may throw [ActionFailed]. */
internal interface ReplayPhone {
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** Until something changed since the last look, at most [ms]. */
    suspend fun change(ms: Long) = sleep(ms)
    /** Waits while the user is still talking. Throws when they corrected or stopped the request, or the phone was locked. */
    suspend fun ready()
    /** An `open` or `settings` line. */
    suspend fun open(line: String)
    suspend fun look(): WayScreen
    suspend fun press(part: WayScreen.Part)
    /** Brings the thing with exactly this title onto the screen. */
    suspend fun reveal(title: String)
}

/**
 * Repeats a way without a model. Before a step the same page must be open with exactly one control of that title, it is pressed once,
 * and afterwards the page must be what it was after this step before. At the first difference the model goes on from there.
 */
internal object WayReplay {
    private const val LOOK_MS = 120L
    private const val AGAIN_MS = 600L
    private const val STILL_MS = 1_000L
    private const val PAGE_MS = 4_000L

    sealed interface Found
    data class One(val part: WayScreen.Part) : Found
    data object None : Found
    data object Several : Found
    /** It is there, but under another window. */
    data object Covered : Found

    /** The one control of the [step]'s kind with exactly its title. A row and the switch in it can share a name and are not the same. */
    fun find(step: OwnStep, s: WayScreen): Found {
        val key = Titles.key(step.title)
        val all = s.parts.filter { p ->
            if (step.kind == OwnStep.Kind.TAB) p.tab != null && p.tab.bar == step.bar && p.tab.name == step.title
            else (if (step.kind == OwnStep.Kind.SWITCH) p.on != null else p.on == null && p.pressable) && p.level == null && Titles.key(Titles.of(p.title)) == key
        }
        val front = all.filter { it.front }
        return if (front.size > 1) Several else front.singleOrNull()?.let(::One) ?: if (all.isEmpty()) None else Covered
    }

    private fun line(first: OwnStep) = if (first.kind == OwnStep.Kind.OPEN) "open \"${first.title}\"" else "settings ${first.title}"

    /** The note names no titles: the model sees the screen, and what was learned stays on the phone. */
    private class Left(var pressed: Int = 0, var proved: Boolean = true) {
        fun over(why: String) = HandedOver("The phone began to repeat this task the way it was done before. It opened the first page and " +
            (if (pressed == 0) "pressed nothing" else "pressed $pressed control${if (pressed == 1) "" else "s"} once") + ". $why" +
            if (proved) "" else " The last press has no proof that it worked. Check the state first and do not repeat it.")
    }

    suspend fun run(way: OwnWay, phone: ReplayPhone) {
        val left = Left()
        phone.ready()
        try {
            phone.open(line(way.steps[0]))
        } catch (e: ActionFailed) {
            stopped(e, phone)
            throw HandedOver("The phone tried to open the first page of this task, without proof that it is there. Nothing was pressed.")
        }
        for (step in way.steps.drop(1)) {
            val before = step.before ?: throw left.over("The next step is not clear.")
            if (step.kind == OwnStep.Kind.SCROLL) {
                // A list that is still loading must not be scrolled past.
                val s = await(before, phone, left, calm = true) { None }.second
                if (Ways.title(step.title) !in s.titles) {
                    phone.ready()
                    try { phone.reveal(step.title) } catch (e: ActionFailed) {
                        stopped(e, phone)
                        throw left.over("The next item is not in the list.")
                    }
                    if (Ways.title(step.title) !in await(before, phone, left) { None }.second.titles) throw left.over("The next item is not in the list.")
                }
                continue
            }
            val find = { s: WayScreen -> find(step, s) }
            val first = (await(before, phone, left, step.kind, find = find).first as One).part
            // It is already so. An app can open on the tab it had last.
            if (step.on != null && first.on == step.on || step.kind == OwnStep.Kind.TAB && first.tab?.selected == true) continue
            phone.ready()
            val (part, s) = again(first, before, phone, find) ?: throw left.over("The page changed before the next press.")
            if (!part.enabled || !part.pressable && step.kind == OwnStep.Kind.TAB) throw left.over("The next control cannot be used now.")
            if (Rules.ask(part.names, s.texts) != Rules.Ask.NOTHING) throw left.over("The next control needs the user's confirmation.")
            left.pressed++
            left.proved = false
            try {
                phone.press(part)
            } catch (e: ActionFailed) {
                stopped(e, phone)
                if (e is NotSent) {
                    left.pressed--
                    left.proved = true
                    throw left.over("The next control changed right before its press, so it was not pressed. Look at the screen. If it is still needed, you may press it.")
                }
                throw left.over("The press was interrupted.")
            }
            val beside = s.beside(step.bar)
            await(step.after, phone, left, step.kind) { now ->
                val there = if (step.kind == OwnStep.Kind.CLICK) None else find(now)
                if (there !is One) there
                // A tab that is selected but still shows the old page has not opened.
                else if (step.kind == OwnStep.Kind.TAB) there.takeIf { it.part.tab?.selected == true && now.beside(step.bar) != beside } ?: None
                else if (there.part.on != step.on) None else there
            }
            left.proved = true
        }
        await(way.steps.last().after, phone, left) { None }
    }

    /** Only a real difference is for the model. The user's own no, a permission prompt, a correction or a locked phone is not. */
    private suspend fun stopped(e: ActionFailed, phone: ReplayPhone) {
        if (e is PromptStop || e.message.orEmpty().startsWith("the user")) throw e
        phone.ready()
    }

    private suspend fun again(first: WayScreen.Part, page: WayProof, phone: ReplayPhone, find: (WayScreen) -> Found): Pair<WayScreen.Part, WayScreen>? {
        val end = phone.now() + AGAIN_MS
        while (true) {
            val s = phone.look()
            val now = if (page.fits(WayTrail.proof(s))) (find(s) as? One)?.part else null
            if (now != null && now.on == first.on && now.tab?.selected == first.tab?.selected) return now to s
            if (phone.now() >= end) return null
            phone.sleep(LOOK_MS)
        }
    }

    /**
     * Until [page] is open and, with a [kind], [find] gives the same one control twice in a row, so a page that is still loading is not
     * believed. [calm]: the same for the whole page. A page that no longer changes ends the wait early.
     */
    private suspend fun await(page: WayProof, phone: ReplayPhone, left: Left, kind: OwnStep.Kind? = null, calm: Boolean = false, find: (WayScreen) -> Found): Pair<Found, WayScreen> {
        val wants = kind == OwnStep.Kind.SWITCH || kind == OwnStep.Kind.TAB || kind == OwnStep.Kind.CLICK && left.proved
        val end = phone.now() + PAGE_MS
        var since = phone.now()
        var last: Found = None
        var held = phone.now()
        var before: Any? = null
        // After a press the page is the only proof, and a switch can jump and fall back.
        val hold = if (left.proved) 0 else Ways.HOLD_MS
        while (true) {
            val s = phone.look()
            val here = page.fits(WayTrail.proof(s))
            val found = if (here) find(s) else None
            val shown = Triple(s.app, s.page, s.parts.map { Triple(it.title, it.on, it.tab?.selected) })
            if (here && !wants && (!calm || shown == before)) return found to s
            val same = found is One && (last as? One)?.part.let { (it?.id == found.part.id || kind == OwnStep.Kind.TAB) && it?.on == found.part.on && it?.tab == found.part.tab }
            if (!same) held = phone.now()
            else if (phone.now() - held >= hold) return found to s
            last = found
            if (shown != before) since = phone.now()
            before = shown
            if (s.parts.isNotEmpty() && phone.now() - since >= STILL_MS || phone.now() >= end) {
                phone.ready() // the phone may have been locked instead
                throw left.over(when {
                    s.app != page.app -> "Another app or an unreadable window is in front."
                    find(s) == Covered -> "Another window is in front of the next control. It may ask something: answer it only if it asks for exactly this, else leave it to the user."
                    !left.proved -> "The page after the press is not what it was the last time."
                    !here -> "Another page is open than the last time."
                    found == Several -> "Several controls have the next name."
                    kind == OwnStep.Kind.TAB -> "The tabs that lead there are not on this page."
                    else -> "The next control is not on this page."
                })
            }
            if (found == None) phone.change(LOOK_MS) else phone.sleep(LOOK_MS)
        }
    }

    /** One short sentence for a switch. An opened page is its own answer. */
    fun said(way: OwnWay, english: Boolean): String? = way.steps.last().let { s ->
        when (s.on) {
            null -> null
            true -> if (english) "${s.title} is on." else "${s.title}: شغال."
            false -> if (english) "${s.title} is off." else "${s.title}: مطفي."
        }
    }
}

/**
 * Tells the user once ever that their repeated requests can run without the model, after the same one went through it twice in this
 * session. The sentences stay in memory. [wanted]: the setting is off and this was never said. [shown] keeps only that it was.
 */
internal class WaysHint(private val wanted: () -> Boolean, private val shown: () -> Unit) {
    private val once = HashSet<String>()

    fun trail(text: String) = if (wanted() && WayWords.learnable(text)) WayTrail(text, keeps = false) else null

    /** True when the request of [trail], answered with [reply], is one that was finished like this before. */
    @Synchronized
    fun due(trail: WayTrail, reply: String) =
        trail.onlyWatched && wanted() && WayWords.finished(reply, trail.sentence) && !once.add(WayWords.key(trail.sentence))

    fun done() = shown()

    companion object {
        /** So that the reply can be read first. */
        const val AFTER_MS = 4_000L
        val SAID = Said("I can do repeated requests like this one faster: turn on Settings → Advanced settings → Remember how my tasks are done.",
            "أقدر أعيد الطلبات المتكررة مثل هذا أسرع: فعّل الإعدادات ← الإعدادات المتقدمة ← تذكّر طريقة تنفيذ طلباتي.")
    }
}

/** The user's own ways for one chat session. [on] is false in guide mode, while the phone is locked and unless the user turned it on. */
internal class OwnWays(
    private val book: WayBook,
    private val on: () -> Boolean,
    private val place: (app: String) -> WayPlace?,
    private val look: () -> WayScreen?,
    /** Why something was not learned. Codes only, and only a debug build writes them down. */
    private val tell: (String) -> Unit = {},
    val hint: WaysHint? = null,
    private val phone: suspend (beforeDispatch: () -> Unit, run: suspend (ReplayPhone) -> Unit) -> Unit,
) {
    fun load() { if (on()) book.load() }

    /** The way for exactly this sentence, when the app, Android and the languages are what they were. */
    fun find(text: String): OwnWay? {
        if (text.length > 128 || !on()) return null
        return book.find(WayWords.key(text))?.takeIf { it.place == place(it.app) }
    }

    fun trail(text: String): WayTrail? {
        if (!on()) return hint?.trail(text)
        if (!WayWords.learnable(text)) return null.also { tell("not learned: ${WayTrail.Why.SENTENCE}") }
        return WayTrail(text, tell = tell)
    }

    /** The words to say, or null when the open page says it. Throws [HandedOver] when the model must go on. */
    suspend fun replay(way: OwnWay, english: Boolean, beforeDispatch: () -> Unit): String? {
        try {
            phone(beforeDispatch) { WayReplay.run(way, it) }
        } catch (e: HandedOver) {
            book.missed(way.key)
            throw e
        }
        book.worked(way.key)
        return WayReplay.said(way, english)
    }

    /** The model finished. [reply] is what it says. */
    fun learn(trail: WayTrail, reply: String) {
        if (trail.spoiled || !trail.keeps || !on()) return
        if (!WayWords.finished(reply, trail.sentence)) return trail.spoil(WayTrail.Why.REPLY)
        val steps = look()?.let(trail::finish) ?: return
        val where = place(steps[0].after.app) ?: return trail.spoil(WayTrail.Why.APP_IS_GONE)
        val key = WayWords.key(trail.sentence)
        book.add(OwnWay(key, trail.sentence.trim(), where, steps))
        tell("run kept: ${steps.joinToString { s -> s.kind.name + s.by?.let { " by $it" }.orEmpty() }}, " + if (book.find(key) != null) "known now" else "once more is needed")
    }

    fun forget(way: OwnWay) = book.remove(way.key)
}
