package app.jusvoq.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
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

    /** [offline] asks for offline recognition only, which fails when the phone has no offline data for the language. */
    private class Recognizer(val offline: Boolean, val create: () -> SpeechRecognizer)

    /** Offline first, then the phone's default service, then Google's. Other apps' recognizers are never picked. */
    private val recognizers: List<Recognizer> = buildList {
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
            add(Recognizer(true) { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) })
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            if (isEmpty()) add(Recognizer(true) { SpeechRecognizer.createSpeechRecognizer(context) })
            add(Recognizer(false) { SpeechRecognizer.createSpeechRecognizer(context) })
        }
        val services = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }
        for (name in GOOGLE) services.firstOrNull { it.packageName == name && it.exported }?.let { service ->
            add(Recognizer(false) { SpeechRecognizer.createSpeechRecognizer(context, ComponentName(service.packageName, service.name)) })
        }
    }
    private val ladder = RecognizerLadder(recognizers.size)
    private var gaveUp = false
    private val cycles = RecognitionCycles<SpeechRecognizer>(
        create = { recognizers.getOrNull(ladder.step)?.create?.invoke() },
        destroy = SpeechRecognizer::destroy,
        now = android.os.SystemClock::elapsedRealtime,
        // Some recognizers deliver a final or error without onEndOfSpeech.
        onInputEnded = { Call.level.value = 0f },
    )
    private var voice: TextToSpeech? = null
    private var closed = false
    private var muted = false
    private var ready = false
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
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, recognizers[ladder.step].offline)
                })
            }
        }.onFailure { failed(RecognizerLadder.NOT_STARTED) }
    }

    private fun restart(delay: Long = 350) {
        main.removeCallbacks(listenAgain)
        if (listenEnabled && !closed && !muted && !speaking) main.postDelayed(listenAgain, delay)
    }

    fun mute(value: Boolean) {
        if (muted == value || closed) return
        muted = value
        // Unmuting is also how the user asks for another try after speech input stopped.
        if (value) pauseInput() else { ladder.reset(); restart() }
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

    /** The code tells which of Android's speech errors it was. It holds nothing about the user. */
    private fun unavailable(error: Int) {
        if (closed) return
        gaveUp = true
        Call.update { it.copy(error = Said("Speech input unavailable (code $error). Type your request, or mute and unmute to try again.",
            "الإملاء غير متاح (رمز $error). اكتب طلبك، أو اكتم الميكروفون وشغّله للمحاولة مرة ثانية.")) }
    }

    private fun understood() {
        ladder.reset()
        if (gaveUp) Call.update { it.copy(error = Said.NONE) }
        gaveUp = false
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

    private fun failed(error: Int) {
        if (closed || muted || speaking) return
        when (val next = ladder.after(error)) {
            is RecognizerLadder.Next.Again -> restart(next.delay)
            RecognizerLadder.Next.Switch -> {
                cycles.interrupt()
                restart(0)
            }
            RecognizerLadder.Next.GiveUp -> {
                cycles.interrupt()
                unavailable(error)
            }
        }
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
            understood()
            restart()
        }

        override fun onError(error: Int) {
            if (!route.error()) return
            cue.discard()
            failed(error)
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
    private companion object {
        val GOOGLE = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
    }
}
