package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCleanupTest {
    @Test fun partialStartupReleasesOnlyAcquiredResourcesOnce() {
        val events = mutableListOf<String>()
        val cleanup = AudioCleanup()
        cleanup.add { events.add("recorder") }
        cleanup.add { events.add("effect"); error("release failed") }
        cleanup.close()
        cleanup.close()
        assertEquals(listOf("effect", "recorder"), events)
    }
}
