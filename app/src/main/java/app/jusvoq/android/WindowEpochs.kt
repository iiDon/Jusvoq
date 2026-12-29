package app.jusvoq.android

import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Tokens that prove the same window stayed in front between two checks.
 * A window event replaces them. So does any screen-off, screen-on or unlock
 * broadcast, because a lock and unlock may deliver no window event at all.
 */
internal class WindowEpochs {
    /** Changes on a new active window. Scroll gestures stay on one window. */
    @Volatile var window: Any = Any()
        private set

    /** Changes on any window list or state change. Private reads stay on one view of the screen. */
    @Volatile var private: Any = Any()
        private set

    /** Changes only on a screen-off, screen-on or unlock. Tells a lock apart from a window change. */
    @Volatile var screen: Any = Any()
        private set

    /**
     * [owner] is the event's package and [selected] the one app a private session may read.
     * The selected app updating its own window (a late title or pane change) keeps the
     * private token. A change to the window list, such as a keyguard, keyboard, shade or
     * split partner, and any other app's window always replace it.
     */
    fun onWindowEvent(type: Int, owner: String? = null, selected: String? = null) {
        val state = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || state && (selected == null || owner != selected)) private = Any()
        if (state) window = Any()
    }

    fun onScreenState(action: String?) {
        if (action !in SCREEN_ACTIONS) return
        screen = Any()
        invalidate()
    }

    fun invalidate() {
        window = Any()
        private = Any()
    }

    companion object {
        val SCREEN_ACTIONS = listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT)
    }
}
