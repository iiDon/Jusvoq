package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What the model did for one request, written down while it happens. It travels with the tool calls of that request. Anything that is
 * not one of the few known steps, or that the screen does not prove, spoils it for good: then nothing is learned from this run.
 * [tell] gets the reason, never a word of the user or the screen. With [keeps] off it writes nothing down and never looks at the
 * screen: it only says whether the steps are of the kind that can be learned.
 */
internal class WayTrail(val sentence: String, val keeps: Boolean = true, private val tell: (String) -> Unit = {}) : AbstractCoroutineContextElement(Key) {
    /** Why a run teaches nothing. */
    enum class Why {
        /** The run did not begin by opening an app or a Settings page. */
        STARTED_ELSEWHERE, OPENED_TWICE, TOO_MANY_STEPS,
        /** A tool or command that is never learned. */
        OTHER_ACTION, FAILED_STEP, CORRECTED,
        /** A place without a name, an unnamed control, one of several with that name, or a grey one. */
        NO_NAME, NOT_ALONE, DISABLED,
        SENSITIVE, USER_WAS_ASKED, CALL_OR_MEDIA, OTHER_APP,
        /** The press changed neither the page's name nor its layout, and selected no tab. */
        NO_PROOF,
        /** The tab was selected before the press. */
        TAB_WAS_OPEN,
        /** The tab is selected now, but nothing else on the page changed. */
        TAB_IS_EMPTY,
        ENDED_SCROLLING, NOTHING_DONE,
        /** These come from around the run. */
        SENTENCE, REPLY, APP_IS_GONE,
    }

    companion object Key : CoroutineContext.Key<WayTrail> {
        /** After the page that was opened first. */
        const val MOST = 3

        fun proof(s: WayScreen) = WayProof(s.app, WayProof.mark(s.page), WayProof.mark(s.view), s.selected.mapValues { WayProof.mark(it.value) })
    }

    private val steps = ArrayList<OwnStep>()
    private var pending: OwnStep? = null
    /** What the page showed beside the tabs before the last press. It stays in memory. */
    private var beside: Set<String> = emptySet()
    private var wasOpen = false
    /** The page was scrolled, so the next control may not be on the first screen. */
    private var moved = false
    /** How many steps ran while nothing is kept. */
    private var count = 0
    @Volatile var spoiled = false
        private set

    @Synchronized
    fun spoil(why: Why) {
        if (!spoiled) tell("not learned: $why after ${steps.size} steps" + (pending ?: steps.lastOrNull())?.let { ", last ${it.kind}" }.orEmpty())
        spoiled = true
        steps.clear()
        pending = null
    }

    /** Right before [c] runs. [title]: what its target is called. [look] is only asked when the step counts. */
    @Synchronized
    fun before(c: Command, title: String?, look: () -> WayScreen) {
        if (spoiled) return
        if (!keeps) return kind(c, title)
        when (c.verb) {
            "wait", "say", "note", "done" -> Unit
            "open", "settings" -> if (steps.isNotEmpty() || moved) spoil(Why.OPENED_TWICE) else if ('"' in c.app) spoil(Why.NO_NAME) else pending =
                if (c.verb == "open") OwnStep(OwnStep.Kind.OPEN, "", null, NOWHERE)
                else OwnStep(OwnStep.Kind.SETTINGS, c.text + if (c.app.isEmpty()) "" else " \"${c.app}\"", null, NOWHERE)
            "scroll" -> when {
                steps.isEmpty() -> spoil(Why.STARTED_ELSEWHERE)
                c.text == "to" && c.with.isEmpty() -> look().let { now ->
                    moved = false
                    if (settled(now)) if (title.isNullOrBlank()) spoil(Why.NO_NAME) else pending = OwnStep(OwnStep.Kind.SCROLL, Titles.of(title), proof(now), NOWHERE)
                }
                c.text == "left" || c.text == "right" -> spoil(Why.OTHER_ACTION)
                else -> moved = true
            }
            "click" -> click(c, title, look)
            else -> spoil(Why.OTHER_ACTION)
        }
    }

    /** The rules of [before] that need no look at the screen. */
    private fun kind(c: Command, title: String?) {
        when (c.verb) {
            "wait", "say", "note", "done" -> return
            "open", "settings" -> if (count > 0) return spoil(Why.OPENED_TWICE)
            "scroll" -> if (count == 0) return spoil(Why.STARTED_ELSEWHERE) else if (c.text == "left" || c.text == "right") return spoil(Why.OTHER_ACTION)
                else if (c.text != "to") return
            "click" -> if (count == 0) return spoil(Why.STARTED_ELSEWHERE) else if (c.target is Target.At || title.isNullOrBlank()) return spoil(Why.NO_NAME)
                else if (WayWords.never(title)) return spoil(Why.CALL_OR_MEDIA)
            else -> return spoil(Why.OTHER_ACTION)
        }
        if (++count > MOST + 1) spoil(Why.TOO_MANY_STEPS)
    }

    /** True when it ran to its end with steps that can be learned, but nothing was kept. */
    @get:Synchronized val onlyWatched get() = !keeps && !spoiled && count > 0

    private fun click(c: Command, title: String?, look: () -> WayScreen) {
        if (steps.isEmpty()) return spoil(Why.STARTED_ELSEWHERE)
        if (c.target is Target.At || title.isNullOrBlank()) return spoil(Why.NO_NAME)
        val now = look()
        if (!settled(now)) return
        val part = when (val t = c.target) {
            is Target.Ref -> now.parts.find { it.id == t.id }
            else -> now.parts.filter { it.front && Titles.key(Titles.of(it.title)) == Titles.key(title) }.let { all -> all.singleOrNull() ?: return spoil(if (all.isEmpty()) Why.NO_NAME else Why.NOT_ALONE) }
        } ?: return spoil(Why.NO_NAME)
        val name = Titles.of(part.title)
        val tab = part.tab
        val step = OwnStep(when { part.on != null -> OwnStep.Kind.SWITCH; tab != null -> OwnStep.Kind.TAB; else -> OwnStep.Kind.CLICK },
            name, proof(now), NOWHERE, part.on?.not(), tab?.bar)
        // A tab is one of its bar. A second bar can have another one with the same name.
        val alone = WayReplay.find(if (tab != null) step.copy(title = tab.name) else step, now) == WayReplay.One(part)
        when {
            !alone -> return spoil(Why.NOT_ALONE)
            !part.enabled -> return spoil(Why.DISABLED)
            part.names.firstOrNull().isNullOrBlank() -> return spoil(Why.NO_NAME)
            now.app != steps[0].after.app -> return spoil(Why.OTHER_APP)
            Rules.ask(part.names, now.texts) != Rules.Ask.NOTHING -> return spoil(Why.SENSITIVE)
            WayWords.never(name) || WayWords.calls(now.app) -> return spoil(Why.CALL_OR_MEDIA)
        }
        // Tabs stay where they are.
        if (moved && tab == null) add(OwnStep(OwnStep.Kind.SCROLL, name, step.before, step.before!!))
        moved = false
        beside = now.beside(tab?.bar)
        wasOpen = tab?.selected == true
        if (!spoiled) pending = step
    }

    /** Right after it ran without an error. */
    @Synchronized
    fun after(look: () -> WayScreen) {
        val step = pending ?: return
        pending = null
        val now = look()
        add(step.copy(after = proof(now), title = when (step.kind) {
            OwnStep.Kind.OPEN -> now.app
            // The model may write it a little differently than the screen.
            OwnStep.Kind.SCROLL -> now.parts.map { Titles.of(it.title) }.firstOrNull { Titles.key(it) == Titles.key(step.title) } ?: step.title
            else -> step.title
        }))
    }

    private fun add(step: OwnStep) {
        if (steps.size > MOST) spoil(Why.TOO_MANY_STEPS) else steps += step
    }

    /** The last step again on a screen that had more time. False when it did not do what a repeat could check. */
    private fun settled(now: WayScreen): Boolean {
        val last = steps.lastOrNull() ?: return true
        // Right after it opened, a page can be unreadable for a moment. Then only this look shows which app it is.
        val step = last.copy(after = proof(now), title = if (last.kind == OwnStep.Kind.OPEN && last.title.isEmpty()) now.app else last.title)
        val home = (if (steps.size == 1) step else steps[0]).after.app
        if (now.app.isEmpty() || now.app != home) return false.also { spoil(Why.OTHER_APP) }
        val still = step.before?.let { it.app == step.after.app && it.page == step.after.page } == true
        val done: OwnStep? = when (step.kind) {
            OwnStep.Kind.OPEN -> step.takeIf { now.app == step.title }
            OwnStep.Kind.SETTINGS -> step.takeIf { now.page.isNotEmpty() }
            OwnStep.Kind.CLICK -> opened(step)
            OwnStep.Kind.TAB -> tab(step, now) ?: opened(step)?.copy(kind = OwnStep.Kind.CLICK, bar = null)
            OwnStep.Kind.SCROLL -> step.takeIf { still && Ways.title(step.title) in now.titles }
            OwnStep.Kind.SWITCH -> step.takeIf { still && (WayReplay.find(step, now) as? WayReplay.One)?.part?.on == step.on }
        }
        if (done != null) steps[steps.lastIndex] = done
        else spoil(if (step.kind != OwnStep.Kind.TAB) Why.NO_PROOF else if (wasOpen) Why.TAB_WAS_OPEN else if (chosen(step, now) != null) Why.TAB_IS_EMPTY else Why.NO_PROOF)
        return done != null
    }

    /** Another page: by its name, or by its layout where the name says nothing. */
    private fun opened(step: OwnStep): OwnStep? {
        val (a, b) = (step.before ?: return null) to step.after
        val by = when {
            !b.page.isNullOrEmpty() && b.page != a.page -> OwnStep.By.PAGE
            !b.view.isNullOrEmpty() && !a.view.isNullOrEmpty() && b.view != a.view -> OwnStep.By.VIEW
            else -> return null
        }
        return step.copy(by = by)
    }

    /** The pressed tab when it is the one selected in its bar now. */
    private fun chosen(step: OwnStep, now: WayScreen): WayScreen.Tab? {
        val name = Titles.tab(step.title)
        return now.parts.mapNotNull { it.tab }.filter { it.bar == step.bar && it.name == name }.singleOrNull()?.takeIf { it.selected }
    }

    private fun tab(step: OwnStep, now: WayScreen): OwnStep? {
        val tab = chosen(step, now)
        if (tab == null || wasOpen || now.beside(tab.bar) == beside) return null
        return step.copy(title = tab.name, by = OwnStep.By.TAB)
    }

    /** The steps when the request ended here, or null when they must not be learned. */
    @Synchronized
    fun finish(now: WayScreen): List<OwnStep>? {
        if (spoiled) return null
        when {
            steps.isEmpty() -> spoil(Why.NOTHING_DONE)
            moved -> spoil(Why.ENDED_SCROLLING)
            pending != null -> spoil(Why.FAILED_STEP)
            settled(now) -> return lean()
        }
        return null
    }

    /**
     * Only what a repeat has to compare. A tab can be pressed from wherever the app opened, as long as its bar is there, so nothing
     * before it counts. The layout is kept only where the page has no better proof.
     */
    private fun lean(): List<OwnStep> {
        val out = ArrayList<OwnStep>()
        for ((i, step) in steps.withIndex()) {
            val free = steps.getOrNull(i + 1)?.kind == OwnStep.Kind.TAB && step.kind in setOf(OwnStep.Kind.OPEN, OwnStep.Kind.SETTINGS)
            val after = when {
                free -> step.after.anywhere()
                step.kind == OwnStep.Kind.TAB -> step.after.copy(view = null, tabs = step.after.tabs.filterKeys { it == step.bar })
                step.kind == OwnStep.Kind.CLICK || step.before == null -> if (step.by == OwnStep.By.VIEW || step.after.page.isNullOrEmpty()) step.after else step.after.copy(view = null)
                else -> out.last().after
            }
            val before = if (step.before == null) null else if (step.kind == OwnStep.Kind.TAB) step.before.anywhere() else out.last().after
            out += step.copy(before = before, after = after)
        }
        return out
    }
}

private val NOWHERE = WayProof("", "")
