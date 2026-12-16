package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class ConfirmedWindowTest {
    @Test fun onlyTheOriginalKnownWindowCanReceiveAConfirmedGesture() {
        assertTrue(sameConfirmedWindow(42, 42))
        assertFalse(sameConfirmedWindow(42, 43))
        assertFalse(sameConfirmedWindow(42, null))
        assertFalse(sameConfirmedWindow(null, 42))
        assertFalse(sameConfirmedWindow(null, null))
        assertFalse(sameConfirmedWindow(-1, -1))
    }
}
