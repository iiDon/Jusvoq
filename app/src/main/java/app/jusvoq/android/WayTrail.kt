package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What the model did for one request, written down while it happens. It travels with the tool calls of that request. Anything that is
 * not one of the few known steps, or that the screen does not prove, spoils it for good: then nothing is learned from this run.
 */
internal class WayTrail(val sentence: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WayTrail> {
        /** After the page that was opened first. */
        const val MOST = 3

        fun proof(s: WayScreen) = WayProof(s.app, s.page)
    }

    private val steps = ArrayList<OwnStep>()
    private var pending: OwnStep? = null
    /** The page was scrolled, so the next control may not be on the first screen. */
    private var moved = false
    @Volatile var spoiled = false
        private set

    @Synchronized
    fun spoil() {
        spoiled = true
        steps.clear()
        pending = null
    }

    /** Right before [c] runs. [title]: what its target is called. [look] is only asked when the step counts. */
    @Synchronized
    fun before(c: Command, title: String?, look: () -> WayScreen) {
        if (spoiled) return
        when (c.verb) {
            "wait", "say", "note", "done" -> Unit
            "open", "settings" -> if (steps.isNotEmpty() || moved || '"' in c.app) spoil() else pending =
                if (c.verb == "open") OwnStep(OwnStep.Kind.OPEN, "", null, NOWHERE)
                else OwnStep(OwnStep.Kind.SETTINGS, c.text + if (c.app.isEmpty()) "" else " \"${c.app}\"", null, NOWHERE)
            "scroll" -> when {
                steps.isEmpty() -> spoil()
                c.text == "to" && c.with.isEmpty() -> look().let { now ->
                    moved = false
                    if (settled(now)) if (title.isNullOrBlank()) spoil() else pending = OwnStep(OwnStep.Kind.SCROLL, Titles.of(title), proof(now), NOWHERE)
                }
                c.text == "left" || c.text == "right" -> spoil()
                else -> moved = true
            }
            "click" -> click(c, title, look)
            else -> spoil()
        }
    }

    private fun click(c: Command, title: String?, look: () -> WayScreen) {
        if (steps.isEmpty() || c.target is Target.At || title.isNullOrBlank()) return spoil()
        val now = look()
        if (!settled(now)) return
        val part = when (val t = c.target) {
            is Target.Ref -> now.parts.find { it.id == t.id }
            else -> now.parts.filter { it.front && Titles.key(Titles.of(it.title)) == Titles.key(title) }.singleOrNull()
        } ?: return spoil()
        val name = Titles.of(part.title)
        val kind = if (part.on == null) OwnStep.Kind.CLICK else OwnStep.Kind.SWITCH
        val alone = WayReplay.find(kind, name, now) == WayReplay.One(part)
        if (!alone || !part.enabled || part.names.firstOrNull().isNullOrBlank() || now.app != steps[0].after.app ||
            Rules.ask(part.names, now.texts) != Rules.Ask.NOTHING || WayWords.never(name) || WayWords.calls(now.app)) return spoil()
        val here = proof(now)
        if (moved) add(OwnStep(OwnStep.Kind.SCROLL, name, here, here))
        moved = false
        if (!spoiled) pending = OwnStep(kind, name, here, NOWHERE, part.on?.not())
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
        if (steps.size > MOST) spoil() else steps += step
    }

    /** The last step again on a screen that had more time. False when it did not do what a repeat could check. */
    private fun settled(now: WayScreen): Boolean {
        val last = steps.lastOrNull() ?: return true
        // Right after it opened, a page can be unreadable for a moment. Then only this look shows which app it is.
        val step = last.copy(after = proof(now), title = if (last.kind == OwnStep.Kind.OPEN && last.title.isEmpty()) now.app else last.title)
        val home = (if (steps.size == 1) step else steps[0]).after.app
        val done = now.app.isNotEmpty() && now.app == home && when (step.kind) {
            OwnStep.Kind.OPEN -> now.app == step.title
            OwnStep.Kind.SETTINGS -> now.page.isNotEmpty()
            OwnStep.Kind.CLICK -> now.page.isNotEmpty() && step.after != step.before
            OwnStep.Kind.SCROLL -> step.after == step.before && Ways.title(step.title) in now.titles
            OwnStep.Kind.SWITCH -> step.after == step.before && (WayReplay.find(step.kind, step.title, now) as? WayReplay.One)?.part?.on == step.on
        }
        if (done) steps[steps.lastIndex] = step else spoil()
        return done
    }

    /** The steps when the request ended here, or null when they must not be learned. */
    @Synchronized
    fun finish(now: WayScreen): List<OwnStep>? {
        if (spoiled || moved || steps.isEmpty() || pending != null || !settled(now)) return null
        return steps.toList()
    }
}

private val NOWHERE = WayProof("", "")
