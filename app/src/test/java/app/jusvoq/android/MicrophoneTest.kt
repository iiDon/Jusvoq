package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class MicrophoneTest {
    @Test fun drainQueuedMutedSamplesUntilEmptyAndLeaveFreshAudio() {
        val reads = ArrayDeque(listOf(1280, 1280, 100, 0, 640))
        drainMutedAudio({ true }) { reads.removeFirst() }
        assertEquals(listOf(640), reads.toList())
        drainMutedAudio({ false }) { fail("Read after stop"); 0 }
        assertThrows(IllegalStateException::class.java) { drainMutedAudio({ true }) { -1 } }
    }

    private val first = CallState(phase = Phase.Listening, startedAt = 10)

    @Test fun rapidToggleDropsOverlappingAudioEvenIfBothEndsAreUnmuted() {
        val muted = first.withMute(true)
        val resumed = muted.withMute(false)
        assertFalse(muted.acceptsAudioFrom(first))
        assertFalse(muted.acceptsAudioFrom(muted))
        assertFalse(resumed.acceptsAudioFrom(muted))
        assertFalse(resumed.acceptsAudioFrom(first))
        assertTrue(resumed.acceptsAudioFrom(resumed))
    }

    @Test fun unrelatedChangesPreserveAudioButNewSessionsDoNot() {
        assertSame(first, first.withMute(false))
        assertTrue(first.copy(speaker = false).acceptsAudioFrom(first))
        assertFalse(first.copy(startedAt = 11).acceptsAudioFrom(first))
    }
}
