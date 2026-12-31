package app.jusvoq.android

/**
 * Notices a phone call on Android 11, which has no notice for it (`addOnModeChangedListener` needs Android 12) but lets every app
 * read the audio mode. [now] looks at once, where a call must not be missed. Between those moments it looks every [EVERY_MS], only
 * while [needed]. All calls belong on the main thread.
 */
internal class ModeCheck(
    private val mode: () -> Int,
    private val later: (Long, () -> Unit) -> (() -> Unit),
    /** False when nothing listens, nothing is read and no call is known, so there is nothing to protect. */
    private val needed: () -> Boolean,
    private val changed: (Int) -> Unit,
) {
    private var last: Int? = null
    private var timer: (() -> Unit)? = null
    private var closed = false

    fun now() {
        if (closed) return
        timer?.invoke()
        timer = later(EVERY_MS) {
            timer = null
            if (needed()) now()
        }
        val mode = mode()
        if (mode == last) return
        last = mode
        changed(mode)
    }

    fun close() {
        closed = true
        timer?.invoke()
        timer = null
    }

    companion object { const val EVERY_MS = 1000L }
}
