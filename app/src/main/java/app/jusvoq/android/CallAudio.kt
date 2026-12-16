package app.jusvoq.android

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Microphone in (16 kHz) and speaker out (24 kHz), in phone-call mode so the agent does not hear itself. */
class CallAudio(context: Context, private val silent: Boolean, private val onMic: (ByteArray) -> Unit, private val onError: () -> Unit, private val onSpeaking: (Boolean) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val queue = LinkedBlockingDeque<ByteArray>(320)
    @Volatile private var running = false
    @Volatile private var speaking = false
    @Volatile var muted = false
    var speaker = true
        set(v) { if (field != v) { field = v; if (running && !silent) route() } }

    val headset get() = Build.VERSION.SDK_INT >= 31 && am.availableCommunicationDevices.any { it.type in HEADSETS }

    /** A headset that is plugged in takes over the sound; when it leaves, the sound goes back to the phone. */
    private val plugs = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
            if (added.any { it.isSink && it.type in HEADSETS }) { Call.update { it.copy(speaker = false) }; route() }
        }

        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
            if (removed.any { it.isSink && it.type in HEADSETS }) { Call.update { it.copy(speaker = true) }; route() }
        }
    }

    @SuppressLint("MissingPermission") // checked before a call starts
    fun start() {
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val rec = AudioRecord(
            if (silent) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, mono, pcm,
            maxOf(AudioRecord.getMinBufferSize(16000, mono, pcm), 6400),
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
        running = true
        if (!silent) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            route()
            am.registerAudioDeviceCallback(plugs, Handler(Looper.getMainLooper()))
        }
        val aec = if (!silent && AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
        } else null
        thread(name = "mic") {
            val buf = ByteArray(1280) // 40 ms
            try {
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    check(n >= 0)
                    if (n == 0) { Thread.sleep(20); continue }
                    if (running) onMic(if (muted) ByteArray(n) else buf.copyOf(n))
                }
            } catch (_: RuntimeException) {
                if (running) onError()
            } finally {
                aec?.release()
                rec.release()
            }
        }
        if (silent) return // nothing to play: the rest of the phone keeps its sound as it is
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(24000).setEncoding(pcm).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, pcm), 9600))
            .build()
        thread(name = "speaker") {
            try {
                track.play()
                while (running) {
                    val chunk = queue.poll(250, TimeUnit.MILLISECONDS)
                    if (chunk == null) { say(false); continue }
                    if (chunk.isEmpty()) { track.pause(); track.flush(); track.play(); say(false); continue }
                    say(true)
                    // Small writes, so an interruption is heard at once.
                    var i = 0
                    while (i < chunk.size && running && queue.peekFirst()?.isEmpty() != true) {
                        val size = minOf(1920, chunk.size - i)
                        Call.voice.value = (loudness(chunk, i, size) / 6000).toFloat().coerceIn(0f, 1f)
                        val n = track.write(chunk, i, size)
                        if (n <= 0) break
                        i += n
                    }
                }
            } catch (_: RuntimeException) {
                if (running) onError()
            } finally {
                track.release()
            }
        }
    }

    private fun say(on: Boolean) { if (speaking != on) { speaking = on; onSpeaking(on) } }

    fun play(pcm: ByteArray) { if (pcm.isNotEmpty() && !silent) queue.offer(pcm) }

    /** The user started talking: drop everything not yet heard. */
    fun interrupt() { queue.clear(); queue.offerFirst(ByteArray(0)) }

    val idle get() = queue.isEmpty() && !speaking

    /** The loudspeaker when chosen; otherwise a connected headset, or the earpiece. */
    private fun route() {
        if (Build.VERSION.SDK_INT >= 31) {
            val order = if (speaker) listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            else HEADSETS + AudioDeviceInfo.TYPE_BUILTIN_EARPIECE + AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            am.availableCommunicationDevices.filter { it.type in order }.minByOrNull { order.indexOf(it.type) }
                ?.let { am.setCommunicationDevice(it) }
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = speaker
        }
    }

    companion object {
        private val HEADSETS = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        ) + if (Build.VERSION.SDK_INT >= 31) listOf(AudioDeviceInfo.TYPE_BLE_HEADSET) else emptyList()

        /** Cheap loudness of 16-bit sound. */
        fun loudness(pcm: ByteArray, from: Int = 0, size: Int = pcm.size): Double {
            var sum = 0.0
            for (i in from until from + size - 1 step 8) { val v = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255); sum += v.toDouble() * v }
            return sqrt(sum / maxOf(1, size / 8))
        }
    }

    fun stop() {
        running = false
        if (silent) return
        am.unregisterAudioDeviceCallback(plugs)
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        am.mode = AudioManager.MODE_NORMAL
    }
}
