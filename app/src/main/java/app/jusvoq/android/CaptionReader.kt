package app.jusvoq.android

/**
 * The captions a reader is looking at while the call keeps adding lines.
 *
 * Returns the frozen snapshot to show, or null to follow the live transcript:
 * - the list reached its end (or the reader pressed "Jump to latest"), so follow again;
 * - the reader drags back toward older lines, so freeze [latest] where it is now;
 * - otherwise keep the current [frozen] snapshot, whatever the call adds meanwhile.
 */
internal fun <T> readerSnapshot(
    frozen: List<T>?, latest: List<T>, moving: Boolean, backward: Boolean, canScrollForward: Boolean,
): List<T>? = when {
    !canScrollForward -> null
    moving && backward && frozen == null -> latest
    else -> frozen
}
