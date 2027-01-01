package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

/** A receipt may only say what the system reported after the change. */
class DeviceActionsTest {
    private fun run(time: VirtualTime = VirtualTime(), block: suspend () -> String): String {
        var out = ""
        CoroutineScope(Job() + time).launch { out = try { block() } catch (e: ActionFailed) { "failed: ${e.message}" } }
        time.run()
        assertNotEquals("it must end", "", out)
        return out
    }

    // ---- flashlight ----

    @Test fun theFlashlightReportsOnlyWhatAndroidConfirmed() {
        fun torch(on: Boolean, start: DeviceActions.Light?, after: DeviceActions.Light?): Pair<String, Int> {
            val time = VirtualTime()
            val light = MutableStateFlow(start)
            var switched = 0
            val out = run(time) {
                DeviceActions.torch(on, light) { switched++; after?.let { time.later(50) { light.value = it } } }
            }
            return out to switched
        }
        assertEquals("flashlight is on" to 1, torch(true, DeviceActions.Light.OFF, DeviceActions.Light.ON))
        assertEquals("flashlight is off" to 1, torch(false, DeviceActions.Light.ON, DeviceActions.Light.OFF))
        assertEquals("already on" , "flashlight is on" to 0, torch(true, DeviceActions.Light.ON, null))
        assertEquals("failed: ${DeviceActions.TORCH_BUSY}" to 0, torch(true, DeviceActions.Light.BUSY, null))
        assertEquals("failed: ${DeviceActions.TORCH_BUSY}" to 1, torch(true, DeviceActions.Light.OFF, DeviceActions.Light.BUSY))
        assertEquals("no confirmation", "failed: ${DeviceActions.TORCH_FAILED}" to 1, torch(true, DeviceActions.Light.OFF, null))
        assertEquals("no first report", "failed: ${DeviceActions.TORCH_FAILED}" to 0, torch(true, null, null))
    }

    // ---- volume ----

    private class Knob(override var level: Int, override val max: Int = 15, override val min: Int = 0,
        override val fixed: Boolean = false, val limit: Int = max) : DeviceActions.Volume {
        override var muted = false
        private var before = level
        override fun set(level: Int) { if (level <= limit) { this.level = level; muted = level == 0 } }
        override fun mute(on: Boolean) {
            if (on && !muted) before = level
            muted = on
            level = if (on) 0 else before
        }
        override fun step(up: Boolean) { level = (level + if (up) 1 else -1).coerceIn(min, limit) }
    }

    @Test fun volumeReceiptsNameTheRealLevel() {
        assertEquals("media volume is 40%", run { DeviceActions.volume("40", Knob(3)) })
        assertEquals("15 steps cannot give exactly half", "media volume is 53%", run { DeviceActions.volume("50", Knob(3)) })
        assertEquals("a small wish is not silence", "media volume is 7%", run { DeviceActions.volume("1", Knob(3)) })
        assertEquals("media volume is 0%", run { DeviceActions.volume("0", Knob(3)) })
        assertEquals("media volume is 100%", run { DeviceActions.volume("100", Knob(3)) })
        assertEquals("safe level", "failed: ${DeviceActions.VOLUME_KEPT} 20%", run { DeviceActions.volume("90", Knob(3, limit = 9)) })
        for (wish in listOf("40", "mute", "unmute"))
            assertEquals("failed: ${DeviceActions.VOLUME_FIXED}", run { DeviceActions.volume(wish, Knob(3, fixed = true)) })
    }

    @Test fun muteAndStepsAreReadBack() {
        val knob = Knob(6)
        assertEquals(DeviceActions.MUTED, run { DeviceActions.volume("mute", knob) })
        assertEquals(0, knob.level)
        assertEquals("media volume is 40%", run { DeviceActions.volume("unmute", knob) })
        assertEquals("nothing to restore", "media volume is 33%", run { DeviceActions.volume("unmute", Knob(0)) })
        assertEquals("a muted zero", "media volume is 30%", run { DeviceActions.volume("unmute", Knob(0, max = 100).apply { muted = true }) })
        assertEquals("few steps", "media volume is 33%", run { DeviceActions.volume("unmute", Knob(0, max = 3)) })
        assertEquals("Android refuses", "failed: ${DeviceActions.VOLUME_KEPT} 0%", run { DeviceActions.volume("unmute", Knob(0, limit = 0)) })
        assertEquals("media volume is 47%", DeviceActions.step(up = true, knob))
        assertEquals("media volume is 40%", DeviceActions.step(up = false, knob))
        assertEquals("already at the top", "media volume is 100%", DeviceActions.step(up = true, Knob(15)))
        assertThrows(ActionFailed::class.java) { DeviceActions.step(up = true, Knob(3, fixed = true)) }
    }

    // ---- media keys ----

    private class Player(val time: VirtualTime, override var active: Boolean, override var ownVoice: Boolean = false,
        val onKey: Player.() -> Unit = {}) : DeviceActions.Media {
        var sent = 0
        override fun send() { sent++; onKey() }
    }

    private fun media(key: String, active: Boolean, ownVoice: Boolean = false, onKey: Player.() -> Unit = {}): String {
        val time = VirtualTime()
        val player = Player(time, active, ownVoice, onKey)
        return run(time) { DeviceActions.media(key, player) }.also { assertEquals("one key", 1, player.sent) }
    }

    @Test fun playAndPauseClaimSuccessOnlyAfterTheSoundChanged() {
        assertEquals(DeviceActions.PLAYING, media("play", false) { time.later(900) { active = true } })
        assertEquals("failed: ${DeviceActions.NOT_PLAYING}", media("play", false))
        assertEquals("a short blip is not music", "failed: ${DeviceActions.NOT_PLAYING}",
            media("play", false) { time.later(140) { active = true }; time.later(200) { active = false } })
        assertEquals(DeviceActions.ALREADY_PLAYING, media("play", true))
        assertEquals("a fade may take a moment", DeviceActions.PAUSED, media("pause", true) { time.later(700) { active = false } })
        assertEquals("a paused browser still counts as playing for a while", DeviceActions.PAUSE_UNVERIFIED, media("pause", true))
        assertEquals(DeviceActions.NOTHING_TO_PAUSE, media("pause", false))
    }

    @Test fun ourOwnVoiceIsNeverTakenForMusic() {
        assertEquals("sent play, ${DeviceActions.UNVERIFIED}", media("play", active = true, ownVoice = true))
        assertEquals("sent pause, ${DeviceActions.UNVERIFIED}", media("pause", active = true, ownVoice = true))
        assertEquals("speech ends, nothing else plays", "failed: ${DeviceActions.NOT_PLAYING}",
            media("play", active = true, ownVoice = true) { time.later(500) { active = false; ownVoice = false } })
        assertEquals("music goes on after the speech", DeviceActions.PLAYING,
            media("play", active = true, ownVoice = true) { time.later(500) { ownVoice = false } })
        assertEquals("sent next, ${DeviceActions.UNVERIFIED}", media("next", active = true, ownVoice = true))
    }

    @Test fun aTrackChangeIsOnlyEverSent() {
        for (key in listOf("next", "previous")) {
            assertEquals("sent $key, ${DeviceActions.TRACK_UNVERIFIED}", media(key, true))
            assertEquals("sent $key, ${DeviceActions.TRACK_SILENT}", media(key, false))
        }
    }

    // ---- what the user is told ----

    @Test fun repliesFollowTheReceiptInBothLanguages() {
        for ((line, receipt, words) in listOf(
            Triple("torch on", DeviceActions.TORCH_ON, "Flashlight on." to "الكشاف شغال."),
            Triple("press volume_up", "pressed volume_up, media volume is 47%", "Volume 47%." to "الصوت 47%."),
            Triple("volume mute", DeviceActions.MUTED, "Media muted." to "كتمت صوت الوسائط."),
            Triple("media pause", DeviceActions.PAUSE_UNVERIFIED,
                "Sent. I can't confirm the change." to "أرسلت الأمر، وما أقدر أتأكد من التغيير."),
            Triple("media pause", DeviceActions.NOTHING_TO_PAUSE, "Nothing is playing." to "ما فيه شي شغال."),
            Triple("media next", "sent next, ${DeviceActions.TRACK_UNVERIFIED}",
                "Sent. I can't confirm the change." to "أرسلت الأمر، وما أقدر أتأكد من التغيير."),
            Triple("media next", "sent next, ${DeviceActions.TRACK_SILENT}",
                "I sent it, but nothing is playing." to "أرسلت الأمر، بس ما فيه شي شغال."),
        )) {
            assertEquals(words.first, LocalReply.done(line, receipt, english = true))
            assertEquals(words.second, LocalReply.done(line, receipt, english = false))
        }
        for (line in listOf("open \"com.whatsapp\"", "press back", "press notifications", "settings wifi", "scroll down"))
            assertNull(line, LocalReply.done(line, "done", english = true))
        assertEquals("The phone kept the volume at 20%.",
            LocalReply.failed("volume 90", "volume 90: ${DeviceActions.VOLUME_KEPT} 20%", english = true))
        assertEquals("ما اشتغل شي. افتح تطبيق الصوت أول.",
            LocalReply.failed("media play", "media play: ${DeviceActions.NOT_PLAYING}", english = false))
        assertEquals("Unlock the phone first.", LocalReply.failed("torch on", "torch on: ${PhoneControl.LOCKED}", english = true))
        val open = "open \"com.whatsapp\""
        assertTrue("permission" in LocalReply.failed(open, "$open: ${PhoneControl.PROMPT_START} more", english = true)!!)
        assertTrue("couldn't confirm" in LocalReply.failed(open, "$open: Started WhatsApp, but", english = true)!!)
        assertTrue("A settings page says why too", "permission" in LocalReply.failed("settings wifi", "settings wifi: ${PhoneControl.PROMPT_START} more", english = true)!!)
        assertEquals("افتح قفل الجوال أول.", LocalReply.failed("settings wifi", "settings wifi: ${PhoneControl.LOCKED}", english = false))
        assertNull(LocalReply.failed("settings wifi", "settings wifi: x", english = true))
        assertNull(LocalReply.failed("press back", "press back: x", english = true))
    }
}
