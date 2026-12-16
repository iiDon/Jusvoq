package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowScopeTest {
    private val app = WindowScope(1, "selected", WindowScope.Kind.Application, true, true, true)
    private val bar = WindowScope(2, "com.android.systemui", WindowScope.Kind.System, edgeBar = true)
    private val own = WindowScope(3, "assistant", WindowScope.Kind.AccessibilityOverlay)
    private fun selected(vararg windows: WindowScope, locked: Boolean = false) =
        WindowScope.selected("selected", "assistant", locked, windows.toList())

    @Test fun onlyOneForegroundOwner() {
        assertEquals(1, selected(own, app, bar))
        assertNull(selected())
        assertNull(selected(app, locked = true))
        assertNull(selected(app.copy(owner = "other")))
        assertNull(selected(app.copy(active = false)))
        assertNull(selected(app.copy(focused = false)))
        assertNull(selected(app.copy(fullScreen = false)))
        assertNull(selected(app.copy(owner = null)))
    }

    @Test fun rejectBeforeReadingAnyText() {
        val extraWindows = listOf(
            app.copy(id = 5),
            app.copy(id = 6, owner = "other"),
            own.copy(owner = "other"),
            bar.copy(edgeBar = false),
            bar.copy(active = true),
            bar.copy(owner = "other"),
            WindowScope(9, "keyboard", WindowScope.Kind.Other),
            WindowScope(10, null, WindowScope.Kind.Other),
        )
        for (extra in extraWindows) {
            assertNull(selected(extra, app))
            assertNull(selected(app, extra))
        }
    }
}
