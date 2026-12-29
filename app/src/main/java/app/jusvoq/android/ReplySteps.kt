package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The tool calls of one written model reply, run in order. The model chose all of them from the screen it saw
 * before the first one, so a later step must prove that its target is still the same thing.
 */
internal class ReplySteps : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReplySteps>

    /** False while another call of the same reply follows. Only the last result needs a new screen. */
    @Volatile var last = true

    /** False for a single command: nothing follows it, so its starting screen is not needed. */
    @Volatile var more = true

    /** True while a search runs its own scrolls. It picks their targets from a fresh screen, not from the plan. */
    @Volatile var searching = false

    private var started = false
    private var origin: Int? = null
    private var scrolled = false

    /**
     * Why [command] may no longer mean what the model planned, or null when it may run. [print] is the screen's
     * fingerprint now. [find] looks up an element number: null when it is unknown, which the press itself refuses.
     */
    fun refusal(command: Command, print: () -> Int?, find: (Int) -> Seen?): String? {
        if (!command.acts) return null
        if (searching) {
            started = true
            moves(command)
            return null
        }
        if (!started) {
            started = true
            if (more) origin = print()
            moves(command)
            return null
        }
        // A visible text is looked up on the current screen, so it cannot be stale.
        val targets = listOfNotNull(command.target, command.to).filter { it !is Target.Named }
        if (targets.isNotEmpty()) {
            val now = print()
            if (now == null || now != origin) for (target in targets) {
                val why = if (target is Target.Ref) find(target.id)?.let(::changed) else COORDINATES
                if (why != null) return why
            }
        }
        moves(command)
        return null
    }

    private fun moves(command: Command) {
        if (command.verb == "scroll" || command.verb == "drag") scrolled = true
    }

    /** A numbered element on a screen that changed since the plan. */
    class Seen(val activeWindow: Boolean, val label: String, val editable: Boolean, val sameLabel: Int)

    private fun changed(e: Seen): String? = when {
        !e.activeWindow -> "Another window opened after the earlier step. $LOOK"
        // A moved list can reuse the same row object, with the same words, for another item.
        scrolled -> "The list moved after this step was planned. $LOOK"
        e.editable -> null
        e.label.isEmpty() -> "The screen changed and this item has no name to check. $LOOK"
        e.sameLabel != 1 -> "The screen changed and several items have this name. $LOOK"
        else -> null
    }
}

private const val LOOK = "Choose again from the current screen."
private const val COORDINATES = "The screen changed, so these coordinates are old. $LOOK"

/** The rest of a reply runs only after a step that worked and whose answer the model did not need to read first. */
internal fun nextStepStands(name: String, result: org.json.JSONObject): Boolean =
    result.optBoolean("ok") && result.optBoolean("found", true) &&
        name in setOf("act", "settings", "draw", "find", "screen", "remember", "forget")
