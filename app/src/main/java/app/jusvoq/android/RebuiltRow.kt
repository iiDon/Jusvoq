package app.jusvoq.android

/**
 * This action sent nothing to the phone: no press, no gesture, no change. Thrown only before the first of them, so whoever asked may
 * look again and press. Any failure after that is a plain [ActionFailed], because the press may have worked.
 */
internal class NotSent(message: String) : ActionFailed(message)

/** What the last check right before a press says about its target. */
internal enum class PressCheck {
    VALID,
    /** Android no longer knows this row. The page may have built it anew. */
    REBUILT,
    WINDOW, HIDDEN, DISABLED, MOVED, RESIZED, CHANGED;

    /**
     * One more look is allowed, because nothing was sent. Never after the user's confirmation: that was for the row they saw.
     * [named]: the caller knew the element or found it by its name, so the new row can be compared with it.
     */
    fun mayLookAgain(confirmed: Boolean, named: Boolean, again: Boolean) = this == REBUILT && !confirmed && named && !again
}

/** Android 11's Wi-Fi panel, for example, builds all of its rows anew shortly after it opened. */
internal object RebuiltRow {
    /** What makes two rows the same one. [names]: everything that can make it sensitive. */
    data class Look(val title: String, val on: Boolean?, val control: Boolean, val clickable: Boolean, val window: Int, val names: List<String>)

    /** The only one of [now] with the same title, state and kind in the same window. */
    fun <T> same(old: T, now: List<T>, look: (T) -> Look): T? {
        fun key(l: Look) = l.copy(title = Titles.key(Titles.of(l.title)), names = emptyList())
        val was = key(look(old))
        return if (was.title.isEmpty()) null else now.filter { key(look(it)) == was }.singleOrNull()
    }

    /** The same, and still nothing that needs the user's confirmation. The old row did not, or this would not be asked. */
    fun <T> pressable(old: T, now: List<T>, texts: String, look: (T) -> Look): T? =
        same(old, now, look)?.takeIf { Rules.ask(look(it).names, texts) == Rules.Ask.NOTHING }
}
