package app.jusvoq.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Flashlight, media volume and media keys without touching the screen. Every receipt says only what the system
 * reported afterwards. No Android types, so it is unit tested. [DeviceControls] connects it to the phone.
 */
internal object DeviceActions {
    enum class Light { ON, OFF, BUSY }

    interface Volume {
        val fixed: Boolean
        val min: Int
        val max: Int
        /** Zero while muted. */
        val level: Int
        val muted: Boolean
        fun set(level: Int)
        fun mute(on: Boolean)
        fun step(up: Boolean)
    }

    interface Media {
        /** Something plays on the media stream. Our own spoken replies count too. */
        val active: Boolean
        val ownVoice: Boolean
        fun send()
    }

    interface Ringer {
        val fixed: Boolean
        /** One of [Ways.RINGS]. */
        val mode: String
        /** Android asks for Do Not Disturb access before an app may silence the phone. */
        val allowed: Boolean
        /** False when Android refused it. */
        fun set(mode: String): Boolean
    }

    const val RINGER_ACCESS = "silent mode needs Do Not Disturb access for Jusvoq, which only the user can allow in Settings"
    const val RINGER_KEPT = "Android did not change the ringer"

    /** Read back, because a phone can keep its own mode, for example during Do Not Disturb. */
    suspend fun ringer(wanted: String, r: Ringer): String {
        if (r.fixed) throw ActionFailed(VOLUME_FIXED)
        val already = r.mode == wanted
        if (!already && (!r.set(wanted) || !within(600) { r.mode == wanted })) throw ActionFailed(if (r.allowed) RINGER_KEPT else RINGER_ACCESS)
        return Ways.receipt(Ways.RINGER, "", wanted, already)
    }

    const val TORCH_ON = "flashlight is on"
    const val TORCH_OFF = "flashlight is off"
    const val TORCH_NONE = "this phone has no back flashlight"
    const val TORCH_BUSY = "flashlight busy: another app is using the camera"
    const val TORCH_FAILED = "the flashlight did not change"
    const val VOLUME_FIXED = "this device has a fixed volume"
    const val VOLUME_KEPT = "Android did not accept the change, media volume is"
    const val MUTED = "media is muted"
    const val PLAYING = "media is playing"
    const val ALREADY_PLAYING = "sent play, media may already have been playing"
    const val NOT_PLAYING = "sent play, but nothing started playing. Open a media app first"
    const val PAUSED = "media paused"
    const val NOTHING_TO_PAUSE = "sent pause, no media is playing"
    const val PAUSE_UNVERIFIED = "sent pause, stop unverified"
    const val UNVERIFIED = "unverified while Jusvoq is speaking"
    const val TRACK_UNVERIFIED = "track change unverified"
    const val TRACK_SILENT = "but no media is playing"

    /** [light] carries what Android reports about the flashlight. Null until its first report. */
    suspend fun torch(on: Boolean, light: StateFlow<Light?>, switch: (Boolean) -> Unit): String {
        val wanted = if (on) Light.ON else Light.OFF
        val before = withTimeoutOrNull(1000) { light.filterNotNull().first() } ?: throw ActionFailed(TORCH_FAILED)
        if (before == Light.BUSY) throw ActionFailed(TORCH_BUSY)
        if (before != wanted) {
            switch(on)
            when (withTimeoutOrNull(2000) { light.first { it == wanted || it == Light.BUSY } }) {
                wanted -> Unit
                Light.BUSY -> throw ActionFailed(TORCH_BUSY)
                else -> throw ActionFailed(TORCH_FAILED)
            }
        }
        return if (on) TORCH_ON else TORCH_OFF
    }

    /** What an unmute gives when the volume was at zero before, so there is nothing to restore. */
    private const val AUDIBLE = 30

    internal fun Volume.percent() = if (max <= 0) 0 else (level * 100f / max).roundToInt()

    private suspend fun within(ms: Long, check: () -> Boolean): Boolean =
        withTimeoutOrNull(ms) { while (!check()) delay(40); true } == true

    private fun Volume.kept(): Nothing = throw ActionFailed("$VOLUME_KEPT ${percent()}%")

    /** [wanted] is a percentage, "mute" or "unmute". The phone has few steps, so the receipt names the real level. */
    suspend fun volume(wanted: String, v: Volume): String {
        if (v.fixed) throw ActionFailed(VOLUME_FIXED)
        when (wanted) {
            "mute" -> {
                v.mute(true)
                if (!within(400) { v.muted || v.level == 0 }) v.kept()
                return MUTED
            }
            "unmute" -> {
                v.mute(false)
                val heard = { !v.muted && v.level > 0 }
                if (!within(400, heard)) {
                    v.set((v.max * AUDIBLE / 100f).roundToInt().coerceIn(maxOf(v.min, 1), v.max))
                    if (!within(400, heard)) v.kept()
                }
            }
            else -> {
                val percent = wanted.toInt()
                // A small percentage must not round down to silence.
                val level = if (percent == 0) v.min else (v.max * percent / 100f).roundToInt().coerceIn(maxOf(v.min, 1), v.max)
                v.set(level)
                // Android can refuse, for example above the safe level for headphones.
                if (!within(400) { v.level == level }) v.kept()
            }
        }
        return "media volume is ${v.percent()}%"
    }

    /** One step, as the volume buttons do. */
    fun step(up: Boolean, v: Volume): String {
        if (v.fixed) throw ActionFailed(VOLUME_FIXED)
        v.step(up)
        return "media volume is ${v.percent()}%"
    }

    /** A media key is only sent. Nobody confirms it, so check whether something plays before claiming anything. */
    suspend fun media(key: String, m: Media): String {
        val before = m.active && !m.ownVoice
        m.send()
        if (key == "next" || key == "previous") {
            delay(300)
            return "sent $key, " + if (before || m.active && !m.ownVoice) TRACK_UNVERIFIED
                else if (m.ownVoice) UNVERIFIED else TRACK_SILENT
        }
        val play = key == "play"
        if (play && before) return ALREADY_PLAYING
        var steady = 0
        val changed = withTimeoutOrNull(if (play) 2500 else 1500) {
            // Two equal looks in a row: a fade or the gap between two sounds is not an answer.
            while (steady < 2) {
                delay(150)
                if (!m.ownVoice && m.active == play) steady++ else steady = 0
            }
            true
        } == true
        return when {
            changed && play -> PLAYING
            changed -> if (before) PAUSED else NOTHING_TO_PAUSE
            m.ownVoice -> "sent $key, $UNVERIFIED"
            play -> throw ActionFailed(NOT_PLAYING)
            // A paused browser holds its silent stream open for about 10 seconds, so this proves nothing.
            else -> PAUSE_UNVERIFIED
        }
    }
}

/** Short words for a request that ran without a model. */
internal object LocalReply {
    private val replies = mapOf(
        DeviceActions.TORCH_ON to Said("Flashlight on.", "الكشاف شغال."),
        DeviceActions.TORCH_OFF to Said("Flashlight off.", "الكشاف مطفي."),
        DeviceActions.TORCH_NONE to Said("This phone has no flashlight I can use.", "ما لقيت كشاف في هذا الجوال."),
        DeviceActions.TORCH_BUSY to Said("Another app is using the camera, so the flashlight is busy.", "فيه تطبيق يستخدم الكاميرا، والكشاف مشغول."),
        DeviceActions.TORCH_FAILED to Said("The flashlight didn't change.", "الكشاف ما تغيّر."),
        PhoneControl.CLOCK_REFUSED to Said("The clock app didn't take it. Set it there by hand.", "تطبيق الساعة ما قبل الطلب. حطه من التطبيق نفسه."),
        DeviceActions.VOLUME_FIXED to Said("This device has a fixed volume.", "مستوى الصوت ثابت في هذا الجهاز."),
        DeviceActions.RINGER_ACCESS to Said("Android needs Do Not Disturb access before I can do that. Allow Jusvoq there in Settings and ask again. Vibrate usually works without it.",
            "أندرويد يطلب صلاحية عدم الإزعاج عشان أسويها. اسمح لـ Jusvoq من الإعدادات واطلبني مرة ثانية. الهزاز غالبًا يشتغل بدونها."),
        DeviceActions.RINGER_KEPT to Said("The phone didn't change the ringer.", "الجوال ما غيّر وضع الرنين."),
        Ways.KEPT to Said("Android didn't let me change it. The page is open, tap it yourself.", "أندرويد ما سمح لي أغيّره. الصفحة مفتوحة، اضغطه بنفسك."),
        DeviceActions.MUTED to Said("Media muted.", "كتمت صوت الوسائط."),
        DeviceActions.PLAYING to Said("Playing.", "اشتغل."),
        DeviceActions.ALREADY_PLAYING to Said("Sent. Something may already have been playing.", "أرسلت الأمر. ممكن فيه شي كان شغال من قبل."),
        DeviceActions.NOT_PLAYING to Said("Nothing started playing. Open a media app first.", "ما اشتغل شي. افتح تطبيق الصوت أول."),
        DeviceActions.PAUSED to Said("Paused.", "وقفته."),
        DeviceActions.NOTHING_TO_PAUSE to Said("Nothing is playing.", "ما فيه شي شغال."),
    )
    private val percent = Regex("(\\d+)%$")

    private val timer = Regex("^gave the clock app a timer of (\\d+) seconds$")

    /** Android only hands the timer over. Nothing reports that it runs, so neither the receipt nor the reply says so. */
    fun timerReceipt(seconds: Long) = "gave the clock app a timer of $seconds seconds"

    fun playing(english: Boolean) = replies.getValue(DeviceActions.PLAYING).let { if (english) it.en else it.ar }

    /** Hours, minutes and seconds with the grammar of each number: دقيقة، دقيقتين، 3 دقايق، 11 دقيقة. */
    fun length(seconds: Int, english: Boolean): String {
        fun arabic(n: Int, one: String, two: String, few: String) = when (n) {
            1 -> one
            2 -> two
            in 3..10 -> "$n $few"
            else -> "$n $one"
        }
        fun english(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"
        val (h, m, s) = Triple(seconds / 3600, seconds / 60 % 60, seconds % 60)
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { if (english) english(it, "hour") else arabic(it, "ساعة", "ساعتين", "ساعات") },
            m.takeIf { it > 0 }?.let { if (english) english(it, "minute") else arabic(it, "دقيقة", "دقيقتين", "دقايق") },
            s.takeIf { it > 0 }?.let { if (english) english(it, "second") else arabic(it, "ثانية", "ثانيتين", "ثواني") },
        ).joinToString(if (english) " " else " و")
    }

    private fun timer(receipt: String): Said? {
        val seconds = timer.find(receipt)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return Said("I gave the clock app a timer for ${length(seconds, true)}.", "أرسلت لتطبيق الساعة مؤقت ${length(seconds, false)}.")
    }

    private val alarm = Regex("^gave the clock app an alarm for (\\d+):(\\d+)$")
    fun alarmReceipt(minutes: Long) = "gave the clock app an alarm for %02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)

    private fun alarm(receipt: String): Said? {
        val (h, m) = alarm.find(receipt)?.destructured?.let { (h, m) -> h.toInt() to m } ?: return null
        val at = "${(h + 11) % 12 + 1}:$m"
        return Said("I gave the clock app an alarm for $at ${if (h < 12) "AM" else "PM"}.", "أرسلت لتطبيق الساعة منبه الساعة $at ${if (h < 12) "صباحًا" else "مساءً"}.")
    }

    /** These change something the screen may not show, so the user needs words. */
    fun needed(line: String) = line.startsWith("torch ") || line.startsWith("volume ") || line.startsWith("media ") ||
        line.startsWith("timer ") || line.startsWith("alarm ") || line.startsWith("switch ") || link(line) || line == "press volume_up" || line == "press volume_down"

    /** These carry the user's own words. */
    internal fun link(line: String) = line.startsWith("search ") || line.startsWith("route ")

    fun done(line: String, receipt: String, english: Boolean): String? {
        if (!needed(line)) return null
        val said = replies[receipt] ?: timer(receipt) ?: alarm(receipt) ?: AppLinks.said(receipt) ?: Ways.said(receipt, english)?.let { Said(it, it) } ?: percent.find(receipt)?.groupValues?.get(1)?.let { Said("Volume $it%.", "الصوت $it%.") }
            ?: if (receipt.endsWith(DeviceActions.TRACK_SILENT)) Said("I sent it, but nothing is playing.", "أرسلت الأمر، بس ما فيه شي شغال.")
            else Said("Sent. I can't confirm the change.", "أرسلت الأمر، وما أقدر أتأكد من التغيير.")
        return if (english) said.en else said.ar
    }

    /** What the history keeps about a local command. [error] is null after a success. */
    fun note(line: String, receipt: String, error: String?) = "$line: " + when {
        error != null -> "blocked or unverified" + if (needed(line)) " (${error.removePrefix("$line: ")})" else ""
        line.startsWith("settings ") -> "requested, destination unverified"
        line.startsWith("open ") || needed(line) -> receipt
        else -> "performed"
    }

    /** Like [done] for one of several commands. Each is named, also an app that is its own answer when opened alone. */
    fun part(line: String, receipt: String, english: Boolean): String = Ways.said(receipt, english, net = false) ?: done(line, receipt, english) ?: when {
        line.startsWith("open ") -> receipt.removePrefix("opened ").let { if (english) "Opened $it." else "فتحت $it." }
        else -> if (english) "Here is the settings page." else "وهذي صفحة الإعدادات."
    }

    /** The internet may be gone after all of [receipts]. */
    fun offline(receipts: List<String>, english: Boolean) = if (receipts.none(Ways::offline) || receipts.any { it.startsWith("wifi is on") || it.startsWith("mobile_data is on") }) null
        else if (english) Ways.NET.en else Ways.NET.ar

    /** What the history keeps about a contact request: the name as the user said it, never the number or the saved name. */
    fun contactNote(request: ContactRequest, ok: Boolean) =
        (if (request.chat) "WhatsApp chat with" else "dialer for") + " \"${request.name}\": " + when {
            !ok -> "blocked or unverified"
            request.chat -> "requested, destination unverified, nothing sent"
            else -> "number filled in, not called"
        }

    /** Null when the opened chat is its own answer. [failure] is null after a success. */
    fun contact(request: ContactRequest, failure: String?, english: Boolean): String? {
        if (failure != null) return failed("open ", failure, english)
        if (request.chat) return null
        return if (english) "The number is ready. Press the call button to call." else "الرقم جاهز، اضغط زر الاتصال."
    }

    /** Null when the general "couldn't verify" sentence says enough. */
    fun failed(line: String, error: String, english: Boolean): String? {
        val open = line.startsWith("open ")
        if (!open && !line.startsWith("settings ") && !needed(line)) return null
        val why = error.removePrefix("$line: ")
        val said = replies[why] ?: when {
            why == PhoneControl.LOCKED -> Said("Unlock the phone first.", "افتح قفل الجوال أول.")
            why.startsWith(PhoneControl.PROMPT_START) ->
                Said("There is a permission request. Please answer it on the screen.", "فيه طلب إذن. رد عليه من الشاشة.")
            link(line) -> AppLinks.failed(why)
            open -> Said("I couldn't confirm that the app opened.", "ما قدرت أتأكد إن التطبيق انفتح.")
            why.startsWith(DeviceActions.VOLUME_KEPT) -> percent.find(why)?.groupValues?.get(1)
                ?.let { Said("The phone kept the volume at $it%.", "الجوال أبقى الصوت على $it%.") }
            else -> null
        } ?: return null
        return if (english) said.en else said.ar
    }
}

/** The phone's side of [DeviceActions]. None of it needs a permission. */
internal class DeviceControls(private val context: Context) {
    private val audio get() = context.getSystemService(AudioManager::class.java)

    suspend fun run(c: Command): String = when (c.verb) {
        "torch" -> torch(c.text == "on")
        "volume" -> DeviceActions.volume(c.text, volume)
        "media" -> DeviceActions.media(c.text, media(c.text))
        "switch" -> DeviceActions.ringer(c.text, ringer)
        else -> throw ActionFailed("unknown command '${c.verb}'")
    }

    fun step(up: Boolean) = DeviceActions.step(up, volume)

    /** Media volume in percent, zero while muted. */
    val level get() = with(DeviceActions) { volume.percent() }

    private suspend fun torch(on: Boolean): String {
        val cameras = context.getSystemService(CameraManager::class.java)
        val ids = try { cameras.cameraIdList } catch (_: CameraAccessException) { throw ActionFailed(DeviceActions.TORCH_FAILED) }
        val id = ids.firstOrNull { id ->
            val about = try { cameras.getCameraCharacteristics(id) } catch (_: Exception) { return@firstOrNull false }
            about.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                about.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: throw ActionFailed(DeviceActions.TORCH_NONE)
        val light = MutableStateFlow<DeviceActions.Light?>(null)
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId == id) light.value = if (enabled) DeviceActions.Light.ON else DeviceActions.Light.OFF
            }

            override fun onTorchModeUnavailable(cameraId: String) {
                if (cameraId == id) light.value = DeviceActions.Light.BUSY
            }
        }
        // Android reports the present state right after this.
        cameras.registerTorchCallback(context.mainExecutor, callback)
        try {
            return DeviceActions.torch(on, light) { wanted ->
                try {
                    cameras.setTorchMode(id, wanted)
                } catch (e: CameraAccessException) {
                    val busy = e.reason == CameraAccessException.CAMERA_IN_USE || e.reason == CameraAccessException.MAX_CAMERAS_IN_USE
                    throw ActionFailed(if (busy) DeviceActions.TORCH_BUSY else DeviceActions.TORCH_FAILED)
                } catch (_: IllegalArgumentException) {
                    throw ActionFailed(DeviceActions.TORCH_NONE)
                }
            }
        } finally {
            cameras.unregisterTorchCallback(callback)
        }
    }

    private val volume = object : DeviceActions.Volume {
        private val stream = AudioManager.STREAM_MUSIC
        override val fixed get() = audio.isVolumeFixed
        override val min get() = audio.getStreamMinVolume(stream)
        override val max get() = audio.getStreamMaxVolume(stream)
        override val level get() = audio.getStreamVolume(stream)
        override val muted get() = audio.isStreamMute(stream)
        override fun set(level: Int) = guarded { audio.setStreamVolume(stream, level, 0) }
        override fun mute(on: Boolean) =
            guarded { audio.adjustStreamVolume(stream, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0) }
        override fun step(up: Boolean) =
            guarded { audio.adjustStreamVolume(stream, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) }

        // Do Not Disturb can forbid it. The readback then shows the old level.
        private fun guarded(change: () -> Unit) { try { change() } catch (_: SecurityException) { } }
    }

    // https://developer.android.com/reference/android/media/AudioManager#setRingerMode(int)
    private val ringer = object : DeviceActions.Ringer {
        private val modes = mapOf("ring" to AudioManager.RINGER_MODE_NORMAL, "vibrate" to AudioManager.RINGER_MODE_VIBRATE, "silent" to AudioManager.RINGER_MODE_SILENT)
        override val fixed get() = audio.isVolumeFixed
        override val mode get() = audio.ringerMode.let { now -> modes.entries.first { it.value == now }.key }
        override val allowed get() = context.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted
        override fun set(mode: String) = try { audio.ringerMode = modes.getValue(mode); true } catch (_: SecurityException) { false }
    }

    val player = object : Player {
        override val active get() = audio.isMusicActive
        override val ownVoice get() = CallService.readingAloud
        override val audible get() = !volume.muted && volume.level > 0
        override fun media(app: String) = AppLinks.media(app) || try {
            context.packageManager.getApplicationInfo(app, 0).category in setOf(ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO)
        } catch (_: PackageManager.NameNotFoundException) { false }
    }

    private fun media(key: String) = object : DeviceActions.Media {
        override val active get() = audio.isMusicActive
        override val ownVoice get() = CallService.readingAloud
        override fun send() {
            val code = when (key) {
                "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            }
            val at = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_UP, code, 0))
        }
    }
}
