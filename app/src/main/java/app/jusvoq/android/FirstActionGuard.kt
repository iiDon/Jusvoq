package app.jusvoq.android

/** Who has input focus, as far as accessibility can tell. */
internal enum class Focus {
    /** A readable window of the app that was just launched. */
    TARGET,
    /** A readable permission controller window. */
    CONTROLLER,
    /** A window Android hides from accessibility has focus, or sits on the screen with the app. */
    HIDDEN,
    /** No window has focus: the screen is changing hands. A new prompt does this before it is listed. */
    NONE,
    /** Another readable window, such as the shade or another app. Not a permission prompt. */
    OTHER,
}

/** What the first-action guard can see. The Android side lives in PhoneControl. */
internal interface FocusScreen {
    fun now(): Long
    suspend fun sleep(ms: Long)
    fun focus(): Focus
}

/**
 * How long the accessibility window list can trail a prompt that is already on the screen.
 * Measured on API 37 (software-GPU emulator): the list shows the app losing focus up to 330 ms
 * after the prompt is drawn, often before it, and up to 1.5 s while the emulator stalled. The
 * hidden prompt window itself is listed 0.5 to 4 s later, so the guard reads the focus, not that
 * window.
 */
internal const val PROMPT_SEEN_LAG_MS = 700L

/** A focus-less screen that lasts this long is treated as a hidden prompt. A switch between two of the app's own screens is shorter. */
internal const val FOCUS_RESOLVE_MS = 600L

private const val POLL_MS = 50L

/** The guard's answer: go on, or stop for a prompt that is readable or hidden. */
internal enum class Guard { CLEAR, CONTROLLER, HIDDEN }

/**
 * The first action after launching an app whose notification permission is still pending.
 * A late prompt that is on the screen by the end of the launch's prompt window reaches the
 * accessibility list at most [PROMPT_SEEN_LAG_MS] later, so [until] is that window's end plus
 * the lag. Before it, wait. A readable controller or a hidden window stops the action at once.
 * Focus that stays with no window for [FOCUS_RESOLVE_MS] counts as a hidden prompt.
 */
internal suspend fun holdFirstAction(screen: FocusScreen, until: Long): Guard {
    var noneSince = -1L
    while (true) {
        val now = screen.now()
        when (screen.focus()) {
            Focus.CONTROLLER -> return Guard.CONTROLLER
            Focus.HIDDEN -> return Guard.HIDDEN
            Focus.NONE -> {
                if (noneSince < 0) noneSince = now
                if (now - noneSince >= FOCUS_RESOLVE_MS) return Guard.HIDDEN
            }
            Focus.TARGET, Focus.OTHER -> {
                noneSince = -1L
                if (now >= until) return Guard.CLEAR
            }
        }
        screen.sleep(POLL_MS)
    }
}

/**
 * Right before each touch of the first action, and after it ran: is a prompt in front? A switch
 * between the app's own screens, or a confirmation closing, resolves within [FOCUS_RESOLVE_MS];
 * a prompt does not.
 */
internal suspend fun checkFocus(screen: FocusScreen): Guard {
    val end = screen.now() + FOCUS_RESOLVE_MS
    while (true) {
        when (screen.focus()) {
            Focus.TARGET, Focus.OTHER -> return Guard.CLEAR
            Focus.CONTROLLER -> return Guard.CONTROLLER
            Focus.HIDDEN -> return Guard.HIDDEN
            Focus.NONE -> if (screen.now() >= end) return Guard.HIDDEN
        }
        screen.sleep(POLL_MS)
    }
}

/**
 * Runs [act] as the first action after a pending launch. [release] ends the guard, and only an
 * action that went through, or failed for another reason, with no prompt in front calls it. After
 * a stop for a prompt or a cancellation the prompt may still be up, or not listed yet, so the next
 * action must be guarded as well. [stop] gets what the action did, or null when it did not finish.
 * [replaced] says that the action opened an app. That launch reports its own prompt and has its own
 * guard, so this one no longer judges the screen. [landed]: the action opened a page, and that page is readable and has
 * the focus, if need be after one more look.
 */
internal suspend fun guardFirstAction(
    screen: FocusScreen, until: Long, stop: (Guard, ran: String?) -> PromptStop, release: () -> Unit,
    replaced: () -> Boolean, landed: suspend () -> Boolean = { false }, act: suspend () -> String,
): String {
    val held = holdFirstAction(screen, until)
    if (held != Guard.CLEAR) throw stop(held, null)
    val done = try {
        act()
    } catch (e: PromptStop) {
        throw e
    } catch (e: ActionFailed) {
        if (replaced()) throw e
        // The prompt can take the screen while the action runs, and then the action only sees
        // an app that went away. Say what happened instead.
        val guard = checkFocus(screen)
        if (guard != Guard.CLEAR) throw stop(guard, null)
        release()
        throw e
    }
    if (replaced()) return done
    // The touch went to the app, but a prompt may have come up between the read and the touch.
    val guard = checkFocus(screen)
    // A page that opens slowly looks the same: no focus yet, or a window without content. Once it is in front, no prompt
    // is over it. The guard stays for the next action all the same.
    if (guard == Guard.HIDDEN && landed()) return done
    if (guard != Guard.CLEAR) throw stop(guard, done)
    release()
    return done
}
