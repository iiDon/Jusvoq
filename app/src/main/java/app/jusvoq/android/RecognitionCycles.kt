package app.jusvoq.android

/** Main-thread owner of a recognizer and its current listener's draft. */
internal class RecognitionCycles<T : Any>(
    private val create: () -> T?,
    private val destroy: (T) -> Unit,
    private val now: () -> Long,
    private val onInputEnded: () -> Unit = {},
) {
    private var input: T? = null
    var draft: SpeechDraft? = null
        private set

    fun start(listen: (T, SpeechDraft) -> Unit) {
        if (draft != null) return
        val device = input ?: checkNotNull(create()).also { input = it }
        val next = SpeechDraft(now)
        draft = next
        listen(device, next)
    }

    // A terminal callback allows the same recognizer to serve the next request.
    fun complete(cycle: SpeechDraft): Boolean {
        if (cycle !== draft) return false
        draft = null
        onInputEnded()
        return true
    }

    // An interrupted recognizer can route late results to its newest listener.
    // Retire it before attaching a new listener, even after a rapid unmute.
    fun interrupt() {
        draft?.let {
            it.cancel()
            draft = null
            onInputEnded()
        }
        val device = input ?: return
        input = null
        destroy(device)
    }
}
