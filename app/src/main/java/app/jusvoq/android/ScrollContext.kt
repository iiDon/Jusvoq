package app.jusvoq.android

/** Only a verified vertical scroll earns a receipt for local follow-ups. */
internal object ScrollReceipt {
    fun confirmed(direction: String) = "scrolled $direction"

    // Labels can update and accessibility nodes can reorder without any vertical movement.
    // [seen]: the list itself reported moving this way. Equal rows can land on the same places after a full page.
    fun vertical(direction: String, beforeY: List<Int>, afterY: List<Int>, seen: Boolean = false): String =
        if (seen || beforeY.isNotEmpty() && afterY.isNotEmpty() && beforeY.sorted() != afterY.sorted()) {
            confirmed(direction)
        } else {
            "swiped $direction, movement unverified. Inspect the screen before repeating."
        }
}

internal data class ScrollWindow(val app: String, val id: Int, val epoch: Any)

/** Only the most recent uninterrupted local request can arm a follow-up. */
internal class ScrollContext(private val now: () -> Long, private val window: () -> ScrollWindow?) {
    class Attempt(val line: String, val window: ScrollWindow?, val expires: Long? = null) {
        val repeat get() = expires != null
        fun verified(receipt: String?) = receipt == ScrollReceipt.confirmed(line.removePrefix("scroll "))
    }

    private var pending: Attempt? = null
    private var last: Attempt? = null

    @Synchronized
    fun clear() {
        pending = null
        last = null
    }

    @Synchronized
    fun begin(text: String, guide: Boolean, busy: Boolean) = begin(SpeechDraft.Prepared(text), guide, busy)

    @Synchronized
    fun begin(request: SpeechDraft.Prepared, guide: Boolean, busy: Boolean): Attempt? {
        val previous = last
        clear()
        if (guide || busy) return null
        if (request.repeat) {
            if (previous == null || !matches(previous)) return null
            pending = previous
            return previous
        }
        val line = request.command ?: return null
        val target = if (line == "scroll up" || line == "scroll down") window() else null
        return Attempt(line, target).also { pending = it }
    }

    private fun matches(step: Attempt) =
        step.window != null && step.window == window() && step.expires != null && now() < step.expires

    @Synchronized
    fun valid(step: Attempt, guide: Boolean): Boolean {
        if (guide || pending !== step) return false
        if (step.repeat) return matches(step)
        return step.window == null || step.window == window()
    }

    @Synchronized
    fun finish(step: Attempt, success: Boolean) {
        if (pending !== step) return
        pending = null
        if (success && step.window != null && step.window == window()) {
            last = Attempt(step.line, step.window, now() + 15_000L)
        }
    }
}
