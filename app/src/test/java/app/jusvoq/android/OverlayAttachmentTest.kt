package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class OverlayAttachmentTest {
    @Test fun rejectionAtEitherWindowPreventsCallAndCleansUp() {
        for (rejected in 0..1) {
            val windows = mutableListOf<Int>()
            var cleanups = 0
            val ready = attachOverlay(rollback = { cleanups++; windows.clear() }) {
                repeat(2) {
                    if (it == rejected) throw IllegalStateException("token expired")
                    windows += it
                }
            }
            assertFalse(ready)
            assertEquals(1, cleanups)
            assertTrue(windows.isEmpty())
        }
    }

    @Test fun bothWindowsStayAttachedOnSuccess() {
        assertTrue(attachOverlay(rollback = { fail("Unexpected cleanup") }) {})
    }
}
