package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Home puts its artwork and its main button. Sizes are dp inside the screen padding. */
class HomeLayoutTest {
    @Test fun landscapePhonesAndTabletsPutTheArtworkBesideTheControls() {
        assertTrue(sideBySide(800f, 340f))
        assertTrue(sideBySide(1200f, 760f))
    }

    @Test fun portraitAndSmallWindowsStayInOneColumn() {
        assertFalse(sideBySide(371f, 860f))
        assertFalse(sideBySide(760f, 1200f))
        // A small split window, or a phone in portrait with the keyboard open.
        assertFalse(sideBySide(371f, 300f))
    }

    @Test fun theMainButtonStaysOnScreenAtNormalTextSizes() {
        assertTrue(pinnedAction(860f, beside = false, fontScale = 1f))
        assertTrue(pinnedAction(340f, beside = true, fontScale = 1f))
    }

    @Test fun largeTextOrAVeryShortScreenScrollsTheMainButton() {
        assertFalse(pinnedAction(860f, beside = false, fontScale = 2f))
        assertFalse(pinnedAction(340f, beside = true, fontScale = 2f))
        assertFalse(pinnedAction(400f, beside = false, fontScale = 1f))
    }
}
