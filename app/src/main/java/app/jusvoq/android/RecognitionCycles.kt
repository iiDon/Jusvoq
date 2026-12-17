package app.jusvoq.android

/**
 * Owner of a recognizer and its current listener's draft. Recognizer calls belong on the main thread.
 * The bookkeeping is locked so a mute or session close from another thread cannot create a second
 * recognizer, complete one cycle twice or leave a draft behind.
 */
internal class RecognitionCycles<T : Any>(
    private val create: () -> T?,
    private val destroy: (T) -> Unit,
    private val now: () -> Long,
    private val onInputEnded: () -> Unit = {},
) {
    private var input: T? = null
    @Volatile var draft: SpeechDraft? = null
        private set

    @Synchronized
    fun start(listen: (T, SpeechDraft) -> Unit) {
        if (draft != null) return
        val device = input ?: checkNotNull(create()).also { input = it }
        val next = SpeechDraft(now)
        draft = next
        listen(device, next)
    }

    // A terminal callback allows the same recognizer to serve the next request.
    @Synchronized
    fun complete(cycle: SpeechDraft): Boolean {
        if (cycle !== draft) return false
        draft = null
        onInputEnded()
        return true
    }

    // An interrupted recognizer can route late results to its newest listener.
    // Retire it before attaching a new listener, even after a rapid unmute.
    @Synchronized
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
