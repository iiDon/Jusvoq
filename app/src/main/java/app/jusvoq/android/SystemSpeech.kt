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
    onEarly: (cycle: Any, words: String) -> Unit,
    onEarlyDrop: () -> Unit,
    private val onText: (SpeechDraft.Final) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val language = Locale.forLanguageTag(if (english) "en-US" else "ar-SA")
    private var listenEnabled = false
    private val cue = EarlyCue({ ms, run ->
        val task = Runnable(run)
        main.postDelayed(task, ms)
        val cancel: () -> Unit = { main.removeCallbacks(task) }
        cancel
    }, onEarly, onEarlyDrop)
    private val cycles = RecognitionCycles<SpeechRecognizer>(
        create = {
            if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else if (SpeechRecognizer.isRecognitionAvailable(context))
                SpeechRecognizer.createSpeechRecognizer(context)
            else null
        },
        destroy = SpeechRecognizer::destroy,
        now = android.os.SystemClock::elapsedRealtime,
        // Some recognizers deliver a final or error without onEndOfSpeech.
        onInputEnded = { Call.level.value = 0f },
    )
    private var voice: TextToSpeech? = null
    private var closed = false
    private var muted = false
    private var ready = false
    private var failures = 0
    private var generation = 0
    @Volatile var speaking = false
        private set

    fun start(listen: Boolean, read: Boolean) {
        listenEnabled = listen
        if (listen) restart(0)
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
        if (listenEnabled && canHear()) runCatching {
            cycles.start { input, cycle ->
                input.setRecognitionListener(Listener(cycle))
                input.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                })
            }
        }.onFailure { cycles.interrupt(); unavailable() }
    }

    private fun restart(delay: Long = 350) {
        main.removeCallbacks(listenAgain)
        if (listenEnabled && !closed && !muted && !speaking) main.postDelayed(listenAgain, delay)
    }

    fun mute(value: Boolean) {
        if (muted == value || closed) return
        muted = value
        if (value) pauseInput() else restart()
    }

    fun speak(text: String) {
        main.post {
            if (closed || !Call.active) return@post
            if (!ready) {
                Call.update { it.copy(error = Said("Voice output unavailable. Showing captions.", "الصوت غير متاح. الرد يظهر كنص.")) }
                return@post
            }
            speaking = true
            pauseInput()
            val id = (++generation).toString()
            val result = voice?.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, id)
            if (result != TextToSpeech.SUCCESS) complete(id)
            else main.postDelayed({ if (speaking && generation.toString() == id) { voice?.stop(); complete(id) } }, 120_000)
        }
    }

    private fun complete(id: String) {
        main.post {
            if (!closed && speaking && id == generation.toString()) {
                speaking = false
                restart()
            }
        }
    }

    fun close() {
        closed = true
        cue.discard()
        main.removeCallbacksAndMessages(null)
        cycles.interrupt()
        voice?.shutdown()
        voice = null
    }

    private fun unavailable() {
        if (!closed) Call.update { it.copy(error = Said("Speech input unavailable. Type your request.", "الإملاء غير متاح. اكتب طلبك.")) }
    }

    private fun first(bundle: Bundle?) =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun canHear() = !closed && !muted && !speaking && Call.active && !Call.state.value.muted

    private fun pauseInput() {
        main.removeCallbacks(listenAgain)
        cue.discard()
        if (cycles.draft != null) cycles.interrupt()
    }

    fun interrupt() {
        if (cycles.draft == null) return
        pauseInput()
        restart()
    }

    private fun handleError(error: Int) {
        if (closed || muted || speaking) return
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) failures = 0
        else failures++
        if (failures >= 3) unavailable() else restart(400L shl failures)
    }

    private inner class Listener(private val cycle: SpeechDraft) : RecognitionListener {
        private val route = SpeechRoute(cycles, cycle, ::canHear, onText)

        override fun onPartialResults(partialResults: Bundle?) {
            val text = first(partialResults)
            route.partial(text)
            if (route.hears()) cue.partial(cycle, text)
        }

        override fun onResults(results: Bundle?) {
            if (!route.result(first(results))) return
            // The final words have taken over a matching early request by now. Any other one is wrong.
            cue.discard()
            failures = 0
            restart()
        }

        override fun onError(error: Int) {
            if (!route.error()) return
            cue.discard()
            handleError(error)
        }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) { if (route.hears()) Call.level.value = (rmsdB / 12).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (route.live) Call.level.value = 0f
            if (route.hears()) cue.speechEnded()
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
