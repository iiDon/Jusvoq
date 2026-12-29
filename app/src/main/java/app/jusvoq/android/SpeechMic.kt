package app.jusvoq.android

import android.annotation.SuppressLint
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Our own microphone for the speech recognizer. It stays open between sentences, so nothing turns off and on.
 * With [cancelEcho] it takes the phone's own sound out of what it hears, and is lost at once if the phone cannot do that.
 */
internal class SpeechMic(private val gate: VoiceGate, val cancelEcho: Boolean, private val onLost: (SpeechMic) -> Unit) {
    @Volatile private var running = true

    @SuppressLint("MissingPermission") // checked before a call starts
    fun start() {
        thread(name = "speech-mic") {
            var recorder: AudioRecord? = null
            var canceller: AcousticEchoCanceler? = null
            try {
                val mono = AudioFormat.CHANNEL_IN_MONO
                val pcm = AudioFormat.ENCODING_PCM_16BIT
                val rec = AudioRecord(
                    if (cancelEcho) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, mono, pcm,
                    maxOf(AudioRecord.getMinBufferSize(RATE, mono, pcm), 6400))
                recorder = rec
                check(rec.state == AudioRecord.STATE_INITIALIZED)
                if (cancelEcho) {
                    canceller = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                    check(canceller?.enabled == true)
                }
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val buf = ByteArray(1280) // 40 ms
                var epoch = gate.epoch
                while (true) {
                    val at = gate.epoch // before the check: after stop() this can only be an old one
                    if (!running) break
                    if (at != epoch) {
                        epoch = at
                        // Sound may have queued up from before listening started again.
                        drainMutedAudio({ running }) { rec.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING) }
                        continue
                    }
                    val n = rec.read(buf, 0, buf.size)
                    check(n >= 0)
                    if (n == 0) Thread.sleep(20) else if (running) gate.hear(buf.copyOf(n), at)
                }
            } catch (_: RuntimeException) {
                if (running) onLost(this)
            } finally {
                canceller?.release()
                recorder?.release()
            }
        }
    }

    fun stop() { running = false }

    companion object { const val RATE = 16_000 }
}

/** Carries our sound to the recognizer's process. Nothing is written to storage. */
@RequiresApi(33)
internal class SoundPipe : VoiceGate.Sink {
    private val reader: ParcelFileDescriptor
    private val writer: ParcelFileDescriptor
    private val left: ParcelFileDescriptor.AutoCloseInputStream

    init {
        val ends = ParcelFileDescriptor.createPipe()
        reader = ends[0]
        writer = ends[1]
        left = ParcelFileDescriptor.AutoCloseInputStream(reader)
        try {
            // A recognizer that does not read must not block the microphone.
            Os.fcntlInt(writer.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
        } catch (failure: ErrnoException) {
            close()
            throw IOException(failure)
        }
    }

    /** Our copy of [reader] stays open for now, because the service is reached a little later. */
    fun addTo(intent: Intent) {
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, reader)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SpeechMic.RATE)
    }

    // Pieces are smaller than PIPE_BUF, so the system writes all of one or none of it.
    override fun offer(pcm: ByteArray) = try {
        Os.write(writer.fileDescriptor, pcm, 0, pcm.size) == pcm.size
    } catch (_: ErrnoException) {
        false
    } catch (_: IOException) {
        false
    }

    /** Asks the system how much is waiting, without reading it. */
    override fun unread() = try { left.available() } catch (_: IOException) { 0 }

    override fun finish() = shut(writer)

    /**
     * Throws away what was not read. Android may still be about to pass [reader] on, and doing that with a closed one
     * can crash the app, so our empty copy is closed later.
     */
    override fun close() {
        shut(writer)
        try {
            val rest = ByteArray(8192)
            do { val n = left.read(rest) } while (n > 0) // cannot block: nobody can write any more
        } catch (_: IOException) {
        }
        Handler(Looper.getMainLooper()).postDelayed({ shut(left) }, 30_000)
    }

    private fun shut(end: java.io.Closeable) = try { end.close() } catch (_: IOException) { }
}
