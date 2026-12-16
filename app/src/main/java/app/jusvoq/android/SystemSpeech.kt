package app.jusvoq.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Speech bridge for request/response models. All recognizer calls are serialized on main. */
internal class SystemSpeech(
    private val context: Context,
    private val english: Boolean,
    private val onText: (SpeechDraft.Final) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val language = Locale.forLanguageTag(if (english) "en-US" else "ar-SA")
    private var input: SpeechRecognizer? = null
    private var voice: TextToSpeech? = null
    private var closed = false
    private var muted = false
    private var ready = false
    private var failures = 0
    private var generation = 0
    private var draft: SpeechDraft? = null
    @Volatile var speaking = false
        private set

    fun start(listen: Boolean, read: Boolean) {
        if (listen) {
            input = runCatching {
                if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else if (SpeechRecognizer.isRecognitionAvailable(context))
                    SpeechRecognizer.createSpeechRecognizer(context)
                else null
            }.getOrNull()
            if (input == null) unavailable() else restart(0)
        }
        if (read) voice = runCatching {
            TextToSpeech(context) { result ->
                main.post {
                    if (!closed && result == TextToSpeech.SUCCESS)
                        ready = (voice?.setLanguage(language) ?: -1) >= 0
                }
            }.apply {
                setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) = Unit
                    override fun onDone(id: String) = complete(id)
                    @Deprecated("Legacy callback")
                    override fun onError(id: String) = complete(id)
                })
            }
        }.getOrNull()
    }

    private val listenAgain = Runnable {
        if (!closed && !muted && !speaking) runCatching {
            val cycle = SpeechDraft(android.os.SystemClock::elapsedRealtime)
            draft = cycle
            input?.setRecognitionListener(Listener(cycle))
            input?.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
        }.onFailure { discard(); unavailable() }
    }

    private fun restart(delay: Long = 350) {
        main.removeCallbacks(listenAgain)
        if (input != null && !closed && !muted && !speaking) main.postDelayed(listenAgain, delay)
    }

    fun mute(value: Boolean) {
        if (muted == value || closed) return
        muted = value
        if (value) {
            discard()
            input?.cancel()
            Call.level.value = 0f
        } else restart()
    }

    fun speak(text: String) {
        main.post {
            if (closed || !Call.active) return@post
            if (!ready) {
                Call.update { it.copy(error = if (english) "Voice output unavailable. Showing captions." else "الصوت غير متاح. الرد يظهر كنص.") }
                return@post
            }
            speaking = true
            discard()
            input?.cancel()
            val id = (++generation).toString()
            val result = voice?.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, id)
            if (result != TextToSpeech.SUCCESS) complete(id)
            else main.postDelayed({ if (speaking && generation.toString() == id) { voice?.stop(); complete(id) } }, 120_000)
        }
    }

    private fun complete(id: String) {
        main.post {
            if (!closed && id == generation.toString()) {
                speaking = false
                restart()
            }
        }
    }

    fun close() {
        discard()
        closed = true
        main.removeCallbacksAndMessages(null)
        input?.destroy()
        voice?.shutdown()
        input = null
        voice = null
    }

    private fun unavailable() {
        if (!closed) Call.update { it.copy(error = if (english) "Speech input unavailable. Type your request." else "الإملاء غير متاح. اكتب طلبك.") }
    }

    private fun first(bundle: Bundle?) =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun canHear() = !closed && !muted && !speaking && Call.active && !Call.state.value.muted

    private fun discard() {
        draft?.cancel()
        draft = null
    }

    fun interrupt() {
        if (draft == null) return
        discard()
        input?.cancel()
        restart()
    }

    private fun handleError(error: Int) {
        discard()
        if (closed || muted || speaking) return
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) failures = 0
        else failures++
        if (failures >= 3) unavailable() else restart(400L shl failures)
    }

    private inner class Listener(private val cycle: SpeechDraft) : RecognitionListener {
        override fun onPartialResults(partialResults: Bundle?) {
            if (cycle === draft && canHear()) cycle.partial(first(partialResults))
        }

        override fun onResults(results: Bundle?) {
            if (cycle !== draft) return
            draft = null
            failures = 0
            if (canHear()) cycle.finish(first(results))?.let(onText) else cycle.cancel()
            restart()
        }

        override fun onError(error: Int) {
            if (cycle === draft) handleError(error)
        }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) { if (cycle === draft && canHear()) Call.level.value = (rmsdB / 12).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() { if (cycle === draft) Call.level.value = 0f }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
