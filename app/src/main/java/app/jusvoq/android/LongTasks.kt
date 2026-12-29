package app.jusvoq.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Who plans the long tasks of a Gemini Live call. The call itself always stays with Gemini. */
enum class LongTasks(val saved: String) {
    Gemini("gemini"), ChatGpt(CHATGPT);

    companion object {
        /** A missing or unknown value never sends anything to OpenAI. */
        fun from(value: String?) = if (value == CHATGPT) ChatGpt else Gemini
    }
}

/**
 * The phone has one driver: either the live model's tool or a delegated task. Single commands already take turns,
 * but the live model could still press something between two steps of the planner.
 */
internal class PhoneTurn(private val delegating: () -> Boolean) {
    private val lock = Mutex()

    /** Waits for the tool that is still running, then keeps the phone until the whole task ends. */
    suspend fun <T> delegated(block: suspend () -> T): T = lock.withLock { block() }

    suspend fun <T> live(block: suspend () -> T): T {
        while (true) {
            if (delegating()) throw ActionFailed(TAKEN)
            if (lock.tryLock()) break
            // The previous driver was stopped and is about to let go.
            delay(10)
        }
        try { return block() } finally { lock.unlock() }
    }

    companion object {
        /** Tools that touch the phone or draw from element numbers. Reading, captions and task stay available. */
        val TOOLS = setOf("act", "settings", "draw", "find", "find_contact")
        const val TAKEN = "Not run: a delegated task is using the phone. Wait for its [note], or call task op=stop first."
    }
}

/**
 * What the user said last in this call, word for word and oldest first. The planner needs it because the task text
 * is the live model's summary, which can lose a name or a limit.
 */
internal fun userWords(lines: List<Line>): List<String> {
    val said = lines.filter { it.fromUser && it.text.isNotBlank() }.takeLast(4).map { it.text.trim() }
    return said.mapIndexed { i, text -> if (i == said.lastIndex) text.take(2000) else text.take(300) }
}

/** Ends a delegated task the moment the user says stop or starts a correction, without waiting for the live model. */
internal class TaskVoice(private val now: () -> Long) {
    private var words = ""
    private var request = false
    private var heardAt = 0L
    private var lateUntil = 0L // a transcript that starts before this belongs to the request behind the task
    @Volatile private var stopped = false
    @Volatile private var answered = false

    /** True when [piece] of the user's transcript must stop the running task. */
    fun heard(piece: String, planning: Boolean): Boolean {
        if (now() - heardAt > PAUSE_MS) words = ""
        heardAt = now()
        // A sentence that began before the task is the request itself, and "stop the alarm" may be a request.
        if (words.isEmpty()) {
            request = !planning || now() < lateUntil
            lateUntil = 0L
        }
        words += piece
        return planning && !request && QuickRequest.interrupts(words)
    }

    fun sentenceEnded() { words = "" }

    /** The live model hands over a task. Its request may still be on the way as text. */
    fun delegated() {
        lateUntil = if (words.isEmpty()) now() + LATE_MS else 0L
        settled()
    }

    /** The task was stopped by the user's voice or a typed message, and the live model does not know it yet. */
    fun stopped() {
        answered = false
        stopped = true
    }

    fun modelAnswered() { answered = true }

    /** The live model stopped or restarted the task itself. */
    fun settled() { stopped = false }

    /** True once, when the model has answered the user. Telling it earlier would talk over them. */
    fun noteDue(): Boolean = (stopped && answered).also { if (it) stopped = false }

    companion object {
        private const val PAUSE_MS = 1500L
        private const val LATE_MS = 2000L
        const val NOTE = "[note] The delegated task stopped when the user spoke. Some of its steps may be done. " +
            "If they asked to stop, do nothing. If they still want it, read the screen, then delegate what is left."
    }
}

/** Added to the note when the user's ChatGPT plan could not finish a task. Nothing else takes over by itself. */
internal const val CHATGPT_FAILED = " This task ran on the user's ChatGPT plan. Tell them the reason in one short sentence. " +
    "Don't delegate it again. You may do what is left yourself, one step at a time, after reading the screen."
