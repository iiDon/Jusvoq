package app.jusvoq.android

import android.media.AudioManager
import org.junit.Assert.*
import org.junit.Test

/** Android 11 tells nobody about a phone call. The real [ModeCheck] and [SpeechRoute], wired like CallService and SystemSpeech. */
class ModeCheckTest {
    private class Rig(own: Boolean = false) {
        val time = VirtualTime()
        var mode = AudioManager.MODE_NORMAL
        var looks = 0
        var state = CallState(phase = Phase.Listening, startedAt = 1)
        var speaking = false
        /** When it was held or let go. */
        val held = mutableListOf<Pair<Long, Boolean>>()
        val requests = mutableListOf<String>()
        val cycles = RecognitionCycles({ Unit }, {}, { time.now })
        val check: ModeCheck = ModeCheck({ looks++; mode }, time::later, { state.onPhone || !state.muted || speaking }) {
            val busy = onPhone(it, own)
            if (busy != state.onPhone) held += time.now to busy
            state = state.withPhone(busy)
            if (busy) { speaking = false; cycles.interrupt() }
        }
        private fun canHear() = !state.muted && !state.onPhone && !speaking

        fun listen(): Boolean {
            check.now()
            if (canHear()) cycles.start { _, _ -> }
            return cycles.draft != null
        }
        fun final(words: String) {
            val route = SpeechRoute(cycles, cycles.draft ?: return, ::canHear) { requests += it.request.text }
            check.now()
            route.result(words)
        }
        /** True when the reply is read aloud. */
        fun read(): Boolean {
            check.now()
            speaking = !state.onPhone
            return speaking
        }
        fun mute(value: Boolean) { state = state.withMute(value); if (!value) check.now() }
        fun pass(ms: Long) = time.run(time.now + ms)
    }

    @Test fun aCallIsNoticedWithinASecondAndSoIsItsEnd() {
        for (call in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            val rig = Rig()
            assertTrue(rig.listen())
            rig.pass(3_300)
            rig.mode = call
            rig.pass(ModeCheck.EVERY_MS)
            assertNull("the recognizer is stopped", rig.cycles.draft)
            assertTrue(rig.state.micBusy)
            assertFalse("no new one starts", rig.listen())
            rig.pass(60_000)
            rig.mode = AudioManager.MODE_NORMAL
            rig.pass(ModeCheck.EVERY_MS)
            assertEquals(listOf(true, false), rig.held.map { it.second })
            assertTrue(rig.held[0].first <= 3_300 + ModeCheck.EVERY_MS)
            assertTrue("the session goes on", rig.listen())
        }
    }

    @Test fun ringingChangesNothing() {
        val rig = Rig()
        rig.listen()
        rig.mode = AudioManager.MODE_RINGTONE
        rig.pass(20_000)
        rig.final("what time is it")
        assertEquals(listOf("what time is it"), rig.requests)
        assertTrue(rig.read())
        assertEquals(0, rig.held.size)
        rig.mode = AudioManager.MODE_IN_CALL // answered
        rig.pass(ModeCheck.EVERY_MS)
        assertFalse("the reply stops", rig.speaking)
    }

    @Test fun theMomentsThatMatterDoNotWaitForTheSlowLook() {
        val before = Rig()
        before.check.now()
        before.pass(100)
        before.mode = AudioManager.MODE_IN_CALL
        assertFalse(before.listen())
        val reply = Rig()
        reply.check.now()
        reply.pass(100)
        reply.mode = AudioManager.MODE_IN_CALL
        assertFalse(reply.read())
    }

    @Test fun wordsSaidIntoACallAreNoRequest() {
        val rig = Rig()
        rig.listen()
        rig.pass(100)
        rig.mode = AudioManager.MODE_IN_CALL
        rig.final("send me the money")
        assertEquals(emptyList<String>(), rig.requests)
    }

    @Test fun ourOwnCommunicationModeIsNoCallButAPhoneCallOverItIs() {
        val rig = Rig(own = true)
        rig.mode = AudioManager.MODE_IN_COMMUNICATION
        rig.check.now()
        rig.pass(10_000)
        assertEquals(0, rig.held.size)
        rig.mode = AudioManager.MODE_IN_CALL
        rig.pass(ModeCheck.EVERY_MS)
        rig.mode = AudioManager.MODE_IN_COMMUNICATION
        rig.pass(ModeCheck.EVERY_MS)
        assertEquals(listOf(true, false), rig.held.map { it.second })
    }

    @Test fun aSessionThatStartsDuringACallWaitsForItsEnd() {
        val rig = Rig()
        rig.mode = AudioManager.MODE_IN_CALL
        assertFalse(rig.listen())
        rig.mode = AudioManager.MODE_NORMAL
        rig.pass(ModeCheck.EVERY_MS)
        assertTrue(rig.listen())
    }

    @Test fun nothingLooksWhileMutedExceptOverAReplyOrACall() {
        val rig = Rig()
        rig.check.now()
        rig.mute(true)
        rig.pass(5_000)
        val quiet = rig.looks
        rig.pass(600_000)
        assertEquals(quiet, rig.looks)
        assertTrue(rig.read())
        rig.pass(3_500)
        rig.mode = AudioManager.MODE_IN_CALL
        rig.pass(ModeCheck.EVERY_MS)
        assertFalse(rig.speaking)
        rig.mode = AudioManager.MODE_NORMAL
        rig.pass(ModeCheck.EVERY_MS)
        assertFalse("its end is noticed too", rig.state.micBusy)
        rig.pass(5_000)
        rig.mode = AudioManager.MODE_IN_CALL
        rig.pass(5_000)
        rig.mute(false)
        assertTrue("seen before anything listens", rig.state.micBusy)
    }

    @Test fun itLooksOnceASecondAndNotAfterTheSession() {
        val rig = Rig()
        rig.check.now()
        rig.pass(60_000)
        assertEquals(61, rig.looks)
        rig.check.close()
        rig.check.now()
        rig.pass(60_000)
        assertEquals(61, rig.looks)
    }
}
