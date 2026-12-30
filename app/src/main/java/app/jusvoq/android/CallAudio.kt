package app.jusvoq.android

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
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

/** Whether [mode] is a call that someone else holds. A spoken session puts the phone in communication mode itself. */
internal fun onPhone(mode: Int, ownCommunication: Boolean) = mode == AudioManager.MODE_IN_CALL ||
    mode == AudioManager.MODE_IN_COMMUNICATION && !ownCommunication

internal inline fun drainMutedAudio(running: () -> Boolean, readAvailable: () -> Int) {
    while (running()) {
        val count = readAvailable()
        check(count >= 0) { "Microphone read failed" }
        if (count == 0) return
    }
}

/** Microphone in (16 kHz) and speaker out (24 kHz), in phone-call mode so the agent does not hear itself. */
class CallAudio(context: Context, private val silent: Boolean, private val onMic: (ByteArray, CallState) -> Unit, private val onError: () -> Unit, private val onSpeaking: (Boolean) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val routing = AudioCleanup()
    private val queue = LinkedBlockingDeque<ByteArray>(320)
    @Volatile private var running = false
    @Volatile private var speaking = false
    var speaker = true
        set(v) { if (field != v) { field = v; if (running && !silent) route() } }

    val headset get() = Build.VERSION.SDK_INT >= 31 && am.availableCommunicationDevices.any { it.type in HEADSETS }

    /** A headset that is plugged in takes over the sound; when it leaves, the sound goes back to the phone. */
    private val plugs = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
            if (running && added.any { it.isSink && it.type in HEADSETS }) { Call.update { it.copy(speaker = false) }; route() }
        }

        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
            if (running && removed.any { it.isSink && it.type in HEADSETS }) { Call.update { it.copy(speaker = true) }; route() }
        }
    }

    @SuppressLint("MissingPermission") // checked before a call starts
    fun start() {
        val input = AudioCleanup()
        val output = AudioCleanup()
        var micStarted = false
        try {
            val mono = AudioFormat.CHANNEL_IN_MONO
            val pcm = AudioFormat.ENCODING_PCM_16BIT
            val rec = AudioRecord(
                if (silent) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, mono, pcm,
                maxOf(AudioRecord.getMinBufferSize(16000, mono, pcm), 6400),
            )
            input.add { rec.release() }
            // Android tells when a call or another app takes the microphone, and when it is ours again.
            val taken = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    val silenced = configs.any { it.clientAudioSessionId == rec.audioSessionId && it.isClientSilenced }
                    if (running) Call.update { if (it.silenced == silenced) it else it.copy(silenced = silenced) }
                }
            }
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
            running = true
            rec.registerAudioRecordingCallback({ it.run() }, taken)
            input.add { rec.unregisterAudioRecordingCallback(taken) }
            if (!silent) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                routing.add { am.mode = AudioManager.MODE_NORMAL }
                if (Build.VERSION.SDK_INT >= 31) routing.add { am.clearCommunicationDevice() }
                route()
                am.registerAudioDeviceCallback(plugs, Handler(Looper.getMainLooper()))
                routing.add { am.unregisterAudioDeviceCallback(plugs) }
            }
            if (!silent && AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(rec.audioSessionId)?.apply {
                    input.add { release() }
                    enabled = true
                }
            }
            val track = if (silent) null else AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(24000).setEncoding(pcm).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                )
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, pcm), 9600))
                .build()
            track?.let { output.add { it.release() } }
            thread(name = "mic") {
                val buf = ByteArray(1280) // 40 ms
                try {
                    if (!running) return@thread
                    var generation = Call.state.value.micGeneration
                    rec.startRecording()
                    check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    while (running) {
                        val start = Call.state.value
                        if (generation != start.micGeneration) {
                            generation = start.micGeneration
                            // AudioRecord may have queued muted samples while this thread was stalled.
                            if (!start.muted) {
                                drainMutedAudio({ running }) {
                                    rec.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                                }
                                continue
                            }
                        }
                        val n = rec.read(buf, 0, buf.size)
                        check(n >= 0)
                        if (n == 0) { Thread.sleep(20); continue }
                        if (running) {
                            val end = Call.state.value
                            onMic(if (end.acceptsAudioFrom(start)) buf.copyOf(n) else ByteArray(n), end)
                        }
                    }
                } catch (_: RuntimeException) {
                    if (running) onError()
                } finally {
                    input.close()
                }
            }
            micStarted = true
            if (track == null) return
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
                    output.close()
                }
            }
        } catch (failure: Throwable) {
            stop()
            if (!micStarted) input.close() // otherwise the recording thread owns it
            output.close()
            throw failure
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
        routing.close()
    }
}

/** Release resources in reverse acquisition order, even if one platform call fails. */
internal class AudioCleanup : AutoCloseable {
    private val actions = ArrayDeque<() -> Unit>()
    fun add(action: () -> Unit) { actions.addFirst(action) }
    override fun close() {
        while (actions.isNotEmpty()) runCatching { actions.removeFirst().invoke() }
    }
}
