package app.jusvoq.android

import android.media.AudioManager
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

    @Test fun aCallHeldBySomeoneElseCountsButOurOwnCommunicationModeDoesNot() {
        assertTrue(onPhone(AudioManager.MODE_IN_CALL, ownCommunication = true))
        assertTrue(onPhone(AudioManager.MODE_IN_CALL, ownCommunication = false))
        assertTrue(onPhone(AudioManager.MODE_IN_COMMUNICATION, ownCommunication = false))
        assertFalse(onPhone(AudioManager.MODE_IN_COMMUNICATION, ownCommunication = true))
        for (mode in listOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE)) assertFalse(onPhone(mode, ownCommunication = false))
    }

    @Test fun soundFromAPhoneCallIsNeverAcceptedNorIsWhatWasRecordedAcrossItsEnd() {
        val call = first.withPhone(true)
        val after = call.withPhone(false)
        assertTrue(call.micBusy)
        assertFalse(call.acceptsAudioFrom(call))
        assertFalse(call.acceptsAudioFrom(first))
        assertFalse(after.acceptsAudioFrom(call))
        assertFalse("queued before the call ended", after.acceptsAudioFrom(first))
        assertTrue(after.acceptsAudioFrom(after))
        assertSame(first, first.withPhone(false))
    }

    @Test fun aSilencedMicrophoneIsBusyWithoutChangingTheMute() {
        val silenced = first.copy(silenced = true)
        assertTrue(silenced.micBusy)
        assertFalse(silenced.muted)
        assertFalse(first.micBusy)
    }
}
