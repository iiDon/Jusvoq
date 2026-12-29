package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The tools of a Live call that are running now. Steps that use the phone run one at a time.
 * In the thinking modes one more step may wait for the running one. It runs only if that one
 * succeeds and nothing stopped it meanwhile, and its own [start] check still passes.
 */
internal class LiveSteps(
    private val scope: CoroutineScope,
    private val run: suspend (ToolCall) -> JSONObject,
    /** Runs before the answer is sent. Stopping it does not lose the result. */
    private val beforeAnswer: suspend (ToolCall, JSONObject) -> Unit = { _, _ -> },
    private val started: () -> Unit = {},
    private val ended: () -> Unit = {},
) {
    private class Step(val call: ToolCall, val alone: Boolean, val valid: () -> Boolean, val answer: (JSONObject) -> Unit)

    private val lock = Any()
    private val jobs = HashMap<String, Job>()
    private var running: Step? = null // the step that has its hands on the phone
    private var waiting: Step? = null

    val busy get() = synchronized(lock) { jobs.isNotEmpty() || running != null }
    val hasWaiting get() = synchronized(lock) { waiting != null }
    fun owns(id: String) = synchronized(lock) { id in jobs || waiting?.call?.id == id }

    /**
     * Called only by the serial message reader. [follow] decides whether a step may wait behind the
     * running one: null refuses it, otherwise the returned check runs again right before the step.
     * Returns false when the step was refused.
     */
    fun start(
        call: ToolCall, alone: Boolean,
        follow: (ahead: ToolCall) -> (() -> Boolean)? = { null },
        answer: (JSONObject) -> Unit,
    ): Boolean {
        val ahead = synchronized(lock) {
            if (!alone || running == null) {
                launch(Step(call, alone, { true }, answer))
                return true
            }
            running.takeIf { waiting == null }
        }
        // Reads the screen, so it must not hold the lock.
        val valid = ahead?.let { follow(it.call) }
        synchronized(lock) {
            if (valid != null && running === ahead) {
                waiting = Step(call, true, valid, answer)
                return true
            }
        }
        answer(tooEarly())
        return false
    }

    /** The server withdrew this call and wants no answer. */
    fun cancel(id: String) {
        synchronized(lock) {
            if (waiting?.call?.id == id) waiting = null
            jobs.remove(id)
        }?.cancel()
    }

    /** The user said something new: what was still waiting is an old idea. */
    fun dropWaiting() {
        synchronized(lock) { waiting.also { waiting = null } }?.let { it.answer(tooEarly()) }
    }

    fun stop() {
        dropWaiting()
        synchronized(lock) { jobs.values.toList() }.forEach { it.cancel() }
    }

    // The lock is held.
    private fun launch(step: Step) {
        var result = JSONObject().put("error", "stopped by the user")
        val job = scope.launch(start = CoroutineStart.LAZY) {
            started()
            result = if (step.valid()) run(step.call) else tooEarly()
            beforeAnswer(step.call, result)
        }
        jobs[step.call.id] = job
        if (step.alone) running = step
        // Unlike a finally block, this also runs for a job that was cancelled before its first line.
        job.invokeOnCompletion { finish(step, result) }
        job.start()
    }

    private fun finish(step: Step, result: JSONObject) {
        synchronized(lock) {
            // A call the server cancelled was already removed and wants no answer.
            val wanted = jobs.remove(step.call.id) != null
            if (wanted) step.answer(result)
            if (running === step) {
                running = null
                val next = waiting
                waiting = null
                // Handed over under the lock, so no other step can start in between.
                if (next != null) if (wanted && result.optBoolean("ok")) launch(next) else next.answer(tooEarly())
            }
        }
        ended()
    }

    companion object {
        fun tooEarly(): JSONObject = JSONObject().put("ok", false).put("error",
            "not run: the step before it was still working. Wait for its result, then choose the next step from the new screen.")
    }
}

/**
 * When the model is really done. With thinking on, turnComplete ends one spoken sentence and only
 * interactionStatus IDLE ends the turn. Without thinking, or without a status, turnComplete ends it.
 */
internal class LiveTurn(private val thinking: Boolean) {
    /** The model said it is still reasoning or waiting for a tool. */
    @Volatile var working = false
        private set
    private var said = ""

    /** True when this message ends the whole turn. */
    fun ends(m: ServerMessage): Boolean {
        if (thinking && !m.interrupted && m.idle == false) working = true
        else if (m.interrupted || m.idle == true) working = false
        return m.interrupted || m.idle == true || m.turnDone && !working
    }

    fun said(words: String) { said = words }

    /** The last thing said in the turn. Progress remarks before it are not the answer. */
    fun takeAnswer() = said.also { said = "" }

    fun reset() { working = false }
}

private val unnamed = Regex("""^#\d+ (?:button|switch) """"", RegexOption.MULTILINE)

/** The text alone cannot tell these controls apart, so the picture must arrive before the result. */
internal fun needsPicture(result: JSONObject): Boolean =
    result.optString("screen").let { "(no readable elements" in it || unnamed.containsMatchIn(it) }
