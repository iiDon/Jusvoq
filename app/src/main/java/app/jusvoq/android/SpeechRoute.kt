package app.jusvoq.android

/**
 * Routes one recognizer listener's callbacks into its own cycle.
 * Only the cycle that [cycles] still owns can record a partial or produce a final, and only while [canHear].
 * A partial never calls [onFinal]. Nothing here touches the phone, a provider or storage.
 */
internal class SpeechRoute<T : Any>(
    private val cycles: RecognitionCycles<T>,
    private val cycle: SpeechDraft,
    private val canHear: () -> Boolean,
    private val onFinal: (SpeechDraft.Final) -> Unit,
) {
    /** False once the cycle was completed, interrupted or replaced. */
    val live get() = cycle === cycles.draft

    /** Live and allowed to listen. */
    fun hears() = live && canHear()

    fun partial(text: String?) {
        if (hears()) cycle.partial(text)
    }

    /** Terminal result. True when it belonged to the live cycle, even if it was dropped. */
    fun result(text: String?): Boolean {
        if (!cycles.complete(cycle)) return false
        if (canHear()) cycle.finish(text)?.let(onFinal) else cycle.cancel()
        return true
    }

    /** Terminal error. True when it belonged to the live cycle. */
    fun error(): Boolean {
        if (!cycles.complete(cycle)) return false
        cycle.cancel()
        return true
    }
}
