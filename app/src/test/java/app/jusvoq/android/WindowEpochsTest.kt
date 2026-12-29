package app.jusvoq.android

import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.*
import org.junit.Test

class WindowEpochsTest {
    private val selected = SessionAccess(restrictedPackage = "fixture.selected")

    /** Mirrors Agent.readOnlyGuard: the window token is null while locked. */
    private fun guard(epochs: WindowEpochs, locked: () -> Boolean) =
        ReadOnlyTurn(selected, { selected }) { epochs.private.takeUnless { locked() } }

    @Test fun lockAndUnlockWithNoWindowEventEndsThePrivateTurn() {
        // Device regression: a PIN lock and unlock between two checks, with no
        // accessibility event, let a stale private reply through.
        for (actions in listOf(
            listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT),
            listOf(Intent.ACTION_SCREEN_OFF),
            listOf(Intent.ACTION_SCREEN_ON),
            listOf(Intent.ACTION_USER_PRESENT),
        )) {
            val epochs = WindowEpochs()
            var locked = false
            val turn = guard(epochs, { locked })
            assertTrue(turn.valid())
            locked = true
            actions.forEach(epochs::onScreenState)
            locked = false
            assertFalse(actions.toString(), turn.valid())
            assertFalse("a stale turn must stay invalid", turn.valid())
            assertThrows(ActionFailed::class.java) { sendIfCurrent(turn, { "payload" }) { fail("sent") } }
            assertTrue("a fresh turn reads again", guard(epochs, { locked }).valid())
        }
    }

    @Test fun onlyAScreenBroadcastReplacesTheScreenToken() {
        val epochs = WindowEpochs()
        val screen = epochs.screen
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        epochs.onScreenState(Intent.ACTION_BATTERY_CHANGED)
        epochs.invalidate()
        assertSame(screen, epochs.screen)
        for (action in WindowEpochs.SCREEN_ACTIONS) {
            val before = epochs.screen
            epochs.onScreenState(action)
            assertNotSame(action, before, epochs.screen)
        }
    }

    @Test fun unrelatedBroadcastsAndContentEventsKeepTheWindow() {
        val epochs = WindowEpochs()
        val turn = guard(epochs) { false }
        val scroll = epochs.window
        epochs.onScreenState(null)
        epochs.onScreenState(Intent.ACTION_BATTERY_CHANGED)
        epochs.onScreenState(Intent.ACTION_CONFIGURATION_CHANGED)
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        epochs.onWindowEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
        assertTrue(turn.valid())
        assertSame(scroll, epochs.window)
    }

    @Test fun windowEventsKeepTheirExistingScope() {
        val epochs = WindowEpochs()
        val turn = guard(epochs) { false }
        val scroll = epochs.window
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        assertFalse(turn.valid())
        assertSame("the window list alone keeps a scroll target", scroll, epochs.window)
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertNotSame(scroll, epochs.window)
        val window = epochs.window
        epochs.onScreenState(Intent.ACTION_SCREEN_OFF)
        assertNotSame("a lock also ends a scroll", window, epochs.window)
    }

    @Test fun selectedAppUpdatingItsOwnWindowKeepsThePrivateTurn() {
        // Device regression: Settings sends a late state change for its own home screen
        // after a relaunch. The turn was dropped with no request and no reply.
        val epochs = WindowEpochs()
        val turn = guard(epochs) { false }
        val scroll = epochs.window
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "fixture.selected", "fixture.selected")
        assertTrue(turn.valid())
        assertNotSame("scroll targets still follow every state change", scroll, epochs.window)
    }

    @Test fun everyOtherWindowChangeStillEndsThePrivateTurn() {
        val state = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val list = AccessibilityEvent.TYPE_WINDOWS_CHANGED
        for ((type, owner, selected) in listOf(
            Triple(state, "fixture.other", "fixture.selected"), // another app in front
            Triple(state, "com.android.systemui", "fixture.selected"), // keyguard or shade
            Triple(state, null, "fixture.selected"), // unknown owner
            Triple(state, "fixture.selected", null), // preview has no selected app
            Triple(list, "fixture.selected", "fixture.selected"), // keyboard, split partner, dialog
            Triple(list, null, "fixture.selected"),
        )) {
            val epochs = WindowEpochs()
            val turn = guard(epochs) { false }
            epochs.onWindowEvent(type, owner, selected)
            assertFalse("$type $owner $selected", turn.valid())
        }
    }

    @Test fun leavingAndReturningToTheSelectedAppEndsTheTurn() {
        val epochs = WindowEpochs()
        val turn = guard(epochs) { false }
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "fixture.other", "fixture.selected")
        epochs.onWindowEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "fixture.selected", "fixture.selected")
        assertFalse(turn.valid())
    }

    @Test fun lockedScreenHasNoWindowEvenWithAnUnchangedToken() {
        val epochs = WindowEpochs()
        var locked = true
        assertFalse(guard(epochs) { locked }.valid())
        locked = false
        val turn = guard(epochs) { locked }
        locked = true
        assertFalse(turn.valid())
    }
}
