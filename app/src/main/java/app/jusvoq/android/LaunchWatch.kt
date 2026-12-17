package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the late-prompt watch can see and do. The Android side lives in PhoneControl. */
internal interface LaunchScreen {
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** Call, session, guide, opt-in and lock checks for an automatic answer. */
    fun permitted(): Boolean
    /** Call and lock checks for letting the person answer a hidden prompt. */
    fun live(): Boolean
    /** The package that owns the active window, or null when Android hides it. */
    fun front(): String?
    /** Verify the notification prompt and press Allow through [touch]. Must not touch otherwise. */
    suspend fun allow(window: LaunchWindow, touch: (() -> Boolean) -> Boolean)
}

/**
 * The accessibility tree trails the screen. A prompt that takes the screen in the last moments of
 * the window is not in it yet, and an action sent then would press the app behind the prompt. So
 * the watch keeps looking, without a new rule for pressing, for this long after the window ends.
 */
internal const val PROMPT_LAG_MS = 300L

/**
 * Answers only the target's notification prompt within [window], exactly as the inline
 * watch did. Then gives a hidden prompt up to six seconds for the person to respond.
 * Returns true when a permission controller is still in front.
 */
internal suspend fun watchLaunchPrompt(
    target: String, window: LaunchWindow, screen: LaunchScreen, touch: (() -> Boolean) -> Boolean,
): Boolean {
    var last: String? = null
    while (window.open(screen.now()) && screen.permitted()) {
        val owner = screen.front() ?: break
        last = owner
        if (owner == target) {
            val wait = window.pollDelay(screen.now())
            if (wait == 0L) break
            screen.sleep(wait)
            continue
        }
        if (isController(owner)) screen.allow(window, touch)
        break
    }
    if (last == target && screen.permitted()) {
        val lagEnds = screen.now() + PROMPT_LAG_MS
        while (screen.permitted() && screen.now() < lagEnds) {
            val owner = screen.front()
            if (owner == target) {
                screen.sleep(50)
                continue
            }
            // Pressing stays inside the window: allow() refuses once the window has closed.
            if (owner != null && isController(owner)) screen.allow(window, touch)
            break
        }
    }
    // Some Android versions hide permission windows entirely. Let the person respond,
    // without guessing coordinates or retrying the permission action.
    val until = screen.now() + 6_000
    while (screen.live() && screen.now() < until) {
        val owner = screen.front()
        if (owner != null && !isController(owner)) break
        screen.sleep(150)
    }
    return isController(screen.front())
}

/**
 * At most one late-prompt watch, running after the launch tool has returned.
 * Every later action and every screen read for a model awaits it first.
 * After [cancel] returns, the cancelled watch can never start a touch.
 */
internal class LaunchWatch(private val scope: CoroutineScope) {
    private inner class Pending(val id: Long) {
        lateinit var job: Job
        var stopped = false
        var promptLeft = false
    }

    private val lock = Any()
    private var pending: Pending? = null
    private var started = 0L

    /** Increases with every started watch. A batch compares it to spot its own launch. */
    val generation: Long get() = synchronized(lock) { started }

    fun start(target: String, window: LaunchWindow, screen: LaunchScreen, done: (prompt: Boolean) -> Unit = {}) {
        cancel()
        synchronized(lock) {
            val run = Pending(++started)
            val touch: (() -> Boolean) -> Boolean = { block ->
                // The lock makes the stop check and the touch one step for cancel().
                synchronized(lock) { !run.stopped && pending === run && block() }
            }
            run.job = scope.launch(start = CoroutineStart.LAZY) {
                var prompt = false
                try {
                    prompt = watchLaunchPrompt(target, window, screen, touch)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: RuntimeException) {
                    // No tool is left to report it. The next action checks the screen itself.
                } finally {
                    synchronized(lock) { if (pending === run && !run.stopped) run.promptLeft = prompt }
                    done(prompt)
                }
            }
            pending = run
            run.job.start()
        }
    }

    /**
     * Waits for the current watch. With [consume], returns true once if it ended with a
     * permission controller still in front, so the next action can stop instead of guessing.
     * A screen read waits without taking that answer from the next action.
     */
    suspend fun await(consume: Boolean = false): Boolean {
        val run = synchronized(lock) { pending } ?: return false
        run.job.join()
        return synchronized(lock) {
            if (pending !== run) return false
            if (!consume) return false
            pending = null
            !run.stopped && run.promptLeft
        }
    }

    val active: Boolean get() = synchronized(lock) { pending?.job?.isActive == true }

    fun cancel() {
        val job = synchronized(lock) {
            val run = pending ?: return
            run.stopped = true
            pending = null
            run.job
        }
        job.cancel()
    }

    companion object {
        /** The connected accessibility service's watch. */
        @Volatile internal var current: LaunchWatch? = null

        /** A stop, correction, takeover, session change or call end: drop the watch at once. */
        fun cancelCurrent() { current?.cancel() }
    }
}
