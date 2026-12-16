package app.jusvoq.android

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Cuts the microphone into whole sentences: starts at a voice, ends after a short silence. */
class Ears(private val onSentence: (ByteArray) -> Unit) {
    private val before = ArrayDeque<ByteArray>() // the moment before the voice, so the first letter is not lost
    private val out = ByteArrayOutputStream()
    private var floor = 120.0 // how loud this room is when nobody talks
    private var loud = 0 // loud pieces in a row
    private var voiced = 0
    private var quiet = 0
    private var talking = false

    /** [pcm] is 40 ms of 16 kHz sound. */
    fun hear(pcm: ByteArray) {
        val level = CallAudio.loudness(pcm)
        val voice = level > (floor * 3).coerceIn(260.0, 1800.0)
        if (!talking) {
            floor += (level - floor) * (if (level < floor) 0.1 else 0.01)
            before.addLast(pcm)
            if (before.size > 12) before.removeFirst()
            loud = if (voice) loud + 1 else 0
            if (loud < 3) return
            talking = true
            voiced = loud
            quiet = 0
            before.forEach { out.write(it) }
            before.clear()
            return
        }
        out.write(pcm)
        if (voice) { voiced++; quiet = 0 } else quiet++
        val full = out.size() > 30 * 32_000
        if (quiet < 22 && !full) return // 0.9 s of silence ends a sentence
        if (full) floor = level // steady noise, not a person
        val sentence = out.toByteArray()
        out.reset()
        talking = false
        loud = 0
        if (voiced >= 7) onSentence(sentence)
    }

    companion object {
        fun wav(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size); put(pcm)
        }.array()
    }
}
