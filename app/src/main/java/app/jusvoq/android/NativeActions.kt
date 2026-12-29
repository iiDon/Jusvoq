package app.jusvoq.android

import android.view.accessibility.AccessibilityNodeInfo

/** One action an element offers. [label] is the app's own name for it and may be empty. */
internal data class NodeAction(val id: Int, val label: String)

/** Which of Android's own accessibility actions fits a command. Plain numbers and names, so it is unit tested. */
internal object NativeActions {
    /** "expand", "collapse" and "dismiss" mean the same thing in every app. */
    private val standard = linkedMapOf(
        "expand" to AccessibilityNodeInfo.ACTION_EXPAND,
        "collapse" to AccessibilityNodeInfo.ACTION_COLLAPSE,
        "dismiss" to AccessibilityNodeInfo.ACTION_DISMISS,
    )

    /**
     * The best listed way to scroll, or null when only a swipe is left. Left and right name a side of the
     * screen. "Forward" follows the reading order in some apps and the screen in others, so with right-to-left
     * text it proves nothing about the side.
     */
    fun scroll(direction: String, rtl: Boolean, listed: Collection<Int>): Int? {
        val forward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val backward = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val wanted = when (direction) {
            "down" -> listOf(android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionPageDown, forward)
            "up" -> listOf(android.R.id.accessibilityActionScrollUp, android.R.id.accessibilityActionPageUp, backward)
            "right" -> listOfNotNull(android.R.id.accessibilityActionScrollRight, android.R.id.accessibilityActionPageRight, forward.takeIf { !rtl })
            "left" -> listOfNotNull(android.R.id.accessibilityActionScrollLeft, android.R.id.accessibilityActionPageLeft, backward.takeIf { !rtl })
            else -> emptyList()
        }
        return wanted.firstOrNull { it in listed }
    }

    /** Did a scroll event move the content this way? An event without a distance reports -1, which proves nothing. */
    fun moved(direction: String, dx: Int, dy: Int): Boolean = when (direction) {
        "down" -> dy > 1
        "up" -> dy < -1
        "right" -> dx > 1
        "left" -> dx < -1
        else -> false
    }

    /** Actions the app itself invented. Android's own have no package (0x00) or its package (0x01) in their number. */
    private fun own(a: NodeAction) = a.id ushr 24 > 1 && a.label.isNotBlank()

    /** The short form shown to the model, which is also accepted back. */
    private fun short(label: String) = label.replace(Regex("\\s+"), " ").replace('"', '\'').trim().take(30).trim()

    /** What to add to an element's line, or nothing for most elements. */
    fun describe(actions: List<NodeAction>): String {
        val names = standard.filterValues { id -> actions.any { it.id == id } }.keys +
            actions.filter(::own).take(4).map { "\"${short(it.label)}\"" }
        return if (names.isEmpty()) "" else " can " + names.joinToString(", ")
    }

    /** The one listed action meant by [wanted], or null when none or several fit. */
    fun choose(wanted: String, actions: List<NodeAction>): NodeAction? {
        val key = Rules.norm(wanted)
        if (key.isEmpty()) return null
        standard[key]?.let { id -> actions.firstOrNull { it.id == id }?.let { return it } }
        val mine = actions.filter(::own)
        return mine.filter { Rules.norm(it.label) == key }.ifEmpty { mine.filter { Rules.norm(short(it.label)) == key } }.singleOrNull()
    }

    fun value(percent: Int, min: Float, max: Float, whole: Boolean): Float =
        (min + (max - min) * percent.coerceIn(0, 100) / 100f).let { if (whole) Math.round(it).toFloat() else it }

    fun percent(value: Float, min: Float, max: Float): Int =
        if (max <= min) 0 else Math.round((value - min) * 100 / (max - min)).coerceIn(0, 100)
}
