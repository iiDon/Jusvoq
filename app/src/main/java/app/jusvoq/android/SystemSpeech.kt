package app.jusvoq.android

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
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
import androidx.annotation.RequiresApi

/** Speech bridge for request/response models. All recognizer calls are serialized on main. */
internal class SystemSpeech(
    private val context: Context,
    private val english: Boolean,
    private val replyVoice: ReplyVoice,
    onEarly: (cycle: Any, words: String, talking: Boolean) -> Unit,
    onEarlyDrop: () -> Unit,
    /** The user stopped this reply before its end. */
    private val onCut: (String) -> Unit,
    /** How much silence ends a sentence with these partial words, see [SentenceEnd]. */
    private val silenceAfter: (String) -> Int,
    /** The same for a reply to these final words, see [Chat.replyAfter]. */
    private val replyAfter: (String) -> Int,
    /** A short sentence for the user about hearing them. [always]: also while a task runs. False when it cannot be shown. */
    private val notice: (said: Said, always: Boolean) -> Boolean,
    /** One of several readings, see [OtherHearing]. */
    private val choose: (List<String>, FloatArray?) -> String?,
    /** Looks for the internet and answers later on the main thread. */
    private val findInternet: ((Boolean) -> Unit) -> Unit,
    /** Looks for a phone call right now where Android does not tell, see [ModeCheck]. May call [hold]. */
    private val checkPhone: () -> Unit,
    /** The first sound of a reply. */
    private val onHeard: () -> Unit,
    private val onText: (SpeechDraft.Final) -> Unit,
) : PartVoice {
    private val main = Handler(Looper.getMainLooper())
    private val language = replyLanguage(english)
    private var listenEnabled = false
    private val cue = EarlyCue({ ms, run ->
        val task = Runnable(run)
        main.postDelayed(task, ms)
        val cancel: () -> Unit = { main.removeCallbacks(task) }
        cancel
    }, onEarly, onEarlyDrop) { gate.heardOut() }

    /** [offline] asks for offline recognition only, which fails when the phone has no offline data for the language. */
    private class Recognizer(val name: String, val offline: Boolean, val create: () -> SpeechRecognizer)

    /** Offline first, then the phone's default service, then Google's. Other apps' recognizers are never picked. */
    private val recognizers: List<Recognizer> = buildList {
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
            add(Recognizer("device", true) { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) })
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            if (isEmpty()) add(Recognizer("default", true) { SpeechRecognizer.createSpeechRecognizer(context) })
            add(Recognizer("default", false) { SpeechRecognizer.createSpeechRecognizer(context) })
        }
        val services = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }
        for (name in GOOGLE) services.firstOrNull { it.packageName == name && it.exported }?.let { service ->
            add(Recognizer(name, false) { SpeechRecognizer.createSpeechRecognizer(context, ComponentName(service.packageName, service.name)) })
        }
    }
    private val ladder = RecognizerLadder(recognizers.size, recognizers.indexOfFirst { !it.offline }.coerceAtLeast(0))
    private var gaveUp = false
    private var offline = false // the user knows that speech needs the internet
    private val notHeard = NotHeard(android.os.SystemClock::elapsedRealtime)
    private val cycles = RecognitionCycles<SpeechRecognizer>(
        create = { recognizers.getOrNull(ladder.step)?.create?.invoke() },
        destroy = SpeechRecognizer::destroy,
        now = android.os.SystemClock::elapsedRealtime,
        // Some recognizers deliver a final or error without onEndOfSpeech.
        onInputEnded = { Call.level.value = 0f },
    )

    // Each start of a recognizer that opens the microphone itself can play a tone. So from Android 13 we keep one quiet
    // microphone open, and start a recognizer on its sound only when someone speaks.
    private val sound = OwnSound(ignoring)
    private var mic: SpeechMic? = null
    private var micLost = false
    private val gate = VoiceGate(
        now = android.os.SystemClock::elapsedRealtime,
        onVoice = { main.post(listenAgain) },
        onIgnored = { main.post(::useItsMicrophone) },
        onFinished = { main.postDelayed(noAnswer, 10_000) },
        onLevel = { Call.level.value = it },
    )

    /** What our own microphone knows about someone who goes on after a pause. */
    val listening: Listening get() = gate

    /** Where a reply is heard. A change makes it louder or quieter in the microphone, so what was learned is wrong then. */
    private data class Place(val sound: SoundPlace, val private: Boolean)

    private val audio = context.getSystemService(AudioManager::class.java)
    private val interruptions = Interruptions()
    private var canceller = AcousticEchoCanceler.isAvailable()
    private var place: Place? = null // set while a voice can stop the reply
    private var ear: Pair<Place, ReplyEar>? = null // of the latest reply on a speaker
    private val echoes = Echoes(if (Call.access.readOnly) null else EchoBook.of(context).also { it.prepare() })
    private var heardOver = false // somebody going on would be heard over the reply to the last words
    private var stoppedAt: Place? = null // where a voice stopped a reply last
    @Volatile private var reading: Reading? = null
    private var voice: TextToSpeech? = null
    private var closed = false
    private var muted = false
    private var held = false
    private var noVoice: Said? = NO_VOICE // null when replies can be read
    private var voiceReady = false // the engine answered
    private var voiceTries = VOICE_TRIES // left while the engine does not offer the chosen voice yet
    private var rate = 1f
    private var generation = 0
    @Volatile var speaking = false
        private set

    fun start(listen: Boolean, read: Boolean) {
        listenEnabled = listen
        if (listen) restart(0)
        if (read) voice = runCatching {
            TextToSpeech(context) { result ->
                main.post {
                    val engine = voice
                    if (closed || engine == null || result != TextToSpeech.SUCCESS) return@post
                    voiceReady = true
                    chooseVoice(engine)
                    rate = engine.setSpeed(context, replyVoice.speed)
                }
            }.apply {
                setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    /** Of the reply this belongs to, with the number of its part. */
                    private inline fun sound(id: String, use: ReplySound.(Int) -> Unit) { reading?.let { r -> r.part(id)?.let { r.sound.use(it) } } }
                    override fun onBeginSynthesis(id: String, rate: Int, format: Int, channels: Int) {
                        if (format == AudioFormat.ENCODING_PCM_16BIT) sound(id) { format(rate, channels, it) }
                    }
                    override fun onAudioAvailable(id: String, audio: ByteArray) { sound(id) { add(audio) } }
                    override fun onStart(id: String) {
                        sound(id) { part -> reached(0, part); if (part == 0) onHeard() }
                    }
                    override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) { sound(id) { reached(frame, it) } }
                    override fun onDone(id: String) = complete(id)
                    @Deprecated("Legacy callback")
                    override fun onError(id: String) = complete(id)
                })
            }
        }.getOrNull()
    }

    /** Also called before the first replies while the engine does not offer the voice, or it would be lost for the session. */
    private fun chooseVoice(engine: TextToSpeech) {
        noVoice = engine.setReplyVoice(english, replyVoice.name)
        voiceTries = if (engine.offers(english, replyVoice.name)) 0 else voiceTries - 1
    }

    private val listenAgain: Runnable = Runnable {
        if (gate.talkedOver && !takeInterruption()) return@Runnable
        checkPhone()
        if (!listenEnabled || !canHear()) return@Runnable
        val own = ownSoundFor()
        if (own == null) closeMic()
        else {
            // The words that stopped a reply come first. After them the usual microphone understands better.
            if (mic?.cancelEcho == true && cycles.draft == null && !gate.arm()) closeMic()
            gate.open()
            openMic(cancelEcho = false)
            if (!gate.arm() && !sound.untested(own)) return@Runnable // the gate calls back when someone speaks
        }
        runCatching {
            cycles.start { input, cycle ->
                val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, recognizers[ladder.step].offline)
                }
                if (Build.VERSION.SDK_INT >= 33 && own != null) SoundPipe().let { gate.attach(it); it.addTo(request) }
                input.setRecognitionListener(Listener(cycle))
                input.startListening(request)
            }
        }.onFailure {
            interruptions.settle(null)
            val again = soundEnded(words = false, RecognizerLadder.NOT_STARTED)
            cycles.interrupt()
            if (again) restart() else failed(RecognizerLadder.NOT_STARTED)
        }
    }

    /** The current recognizer's name when it should listen to our microphone, null when it must use its own. */
    private fun ownSoundFor() =
        if (Build.VERSION.SDK_INT < 33 || micLost) null else recognizers.getOrNull(ladder.step)?.name?.takeIf(sound::usable)

    private fun openMic(cancelEcho: Boolean) {
        if (mic == null) mic = SpeechMic(gate, cancelEcho) { lost -> main.post { micLost(lost) } }.also { it.start() }
    }

    /**
     * Keeps our microphone open while a reply is read, so a voice can stop it. No recognizer starts until then.
     * Does nothing where that is not safe. The user can still tap the island.
     */
    private fun listenOver(until: Long = 0, before: List<ByteArray> = emptyList()) {
        gate.pause()
        place = null
        learnEcho()
        val playing = reading ?: return
        if (Build.VERSION.SDK_INT < 33 || closed || held || !listenEnabled) return
        val proven = ownSoundFor()?.let(sound::proven) == true
        val here = place()
        if (!interruptions.allowed(muted || Call.state.value.muted, proven, here.private, canceller)) return
        if (mic?.cancelEcho == here.private) closeMic()
        place = here
        gate.open(goingOn = before.isNotEmpty() && mic != null)
        // What an earlier session learned is only used where it makes a difference.
        val echo = echoes.of(here.sound)?.takeIf { heardOver || it.margin <= ReplyEar.FIRST_MARGIN }
        val own = ReplyEar(playing.sound.takeUnless { here.private }, echo, until)
        ear = if (here.private) null else here to own
        gate.guard(own, before)
        openMic(cancelEcho = !here.private)
    }

    /** Like [Interruptions.settle]. A reply that stopped itself also shows that its echo was louder than we knew. */
    private fun settled(words: SpeechDraft.Prepared?): Boolean {
        val doubtful = interruptions.doubtful
        return interruptions.settle(words).also { real -> if (doubtful && !real) stoppedAt?.let { ear = null; echoes.fooled(it.sound) } }
    }

    private fun learnEcho() {
        ear?.let { (where, own) -> own.learnedEcho?.let { echoes.learned(where.sound, it) } }
        ear = null
    }

    /**
     * True when someone who goes on just after a reply began would be heard. Otherwise their words would be lost, because
     * reading closes the microphone or, on a speaker, drowns them.
     */
    private fun hearsOverReply(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || closed || held || !listenEnabled || !gate.attached) return false
        val proven = ownSoundFor()?.let { gate.read || sound.proven(it) } == true
        val here = place()
        if (!interruptions.allowed(muted || Call.state.value.muted, proven, here.private, canceller)) return false
        if (here.private) return true
        learnEcho()
        return echoes.of(here.sound)?.let { gate.louderThan(it.level) } == true
    }

    /** Android cannot tell Bluetooth headphones from a Bluetooth speaker, so [PRIVATE] has only the newer kind. */
    @RequiresApi(33)
    private fun place(): Place {
        val replies = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val devices = audio.getAudioDevicesForAttributes(replies)
        val private = devices.isNotEmpty() && devices.all { it.type in PRIVATE }
        // Android gives the name of the phone when an output has none. That is right only for the phone's own speaker.
        fun name(d: AudioDeviceInfo) = d.productName?.toString().orEmpty().takeIf { it != Build.MODEL || d.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || d.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE }.orEmpty()
        return Place(SoundPlace.of(devices.map { Triple(it.type, name(it), it.id) }, if (private) 0 else audio.getStreamVolume(AudioManager.STREAM_MUSIC)), private)
    }

    /** Someone talked over a reply. False when that cannot be trusted. Then the reply goes on. */
    private fun takeInterruption(): Boolean {
        val before = place
        val playing = reading
        if (Build.VERSION.SDK_INT < 33 || before == null || playing == null || closed || muted || !Call.active || Call.state.value.muted) {
            gate.pause()
            return false
        }
        if (before != place()) {
            // A headset was unplugged or the volume changed. That alone can sound like a voice.
            if (speaking) listenOver() else { gate.pause(); restart() }
            return false
        }
        interruptions.stopped(playing.text, speaker = !before.private)
        stoppedAt = before
        stopReading()
        return true
    }

    /** [byUser]: false when the reply itself went wrong. */
    private fun stopReading(byUser: Boolean = true) {
        val playing = reading ?: return
        reading = null
        place = null
        if (!speaking) return // it had just ended by itself
        speaking = false
        voice?.stop()
        if (byUser) onCut(playing.text)
    }

    /** True when a reply was being read. Muted stays muted. */
    fun stopReply(): Boolean {
        if (closed || !speaking) return false
        pauseInput()
        stopReading()
        restart(0)
        return true
    }

    private fun closeMic() {
        gate.pause()
        mic?.stop()
        mic = null
    }

    private fun micLost(lost: SpeechMic) {
        if (closed || lost !== mic) return
        // Without echo cancelling only the speaker loses its voice interruption.
        if (lost.cancelEcho) canceller = false else micLost = true
        pauseInput()
        closeMic()
        restart(0)
    }

    /** The recognizer opened the microphone itself. Leave it to it, and let this cycle go on. */
    private fun useItsMicrophone() {
        if (closed || !gate.ignored()) return
        ownSoundFor()?.let(sound::ignores)
        closeMic()
    }

    /** All sound was handed over long ago, and still no result or error came. */
    private val noAnswer: Runnable = Runnable {
        if (closed || cycles.draft == null || !gate.attached) return@Runnable
        ownSoundFor()?.let(sound::hung)
        interruptions.settle(null)
        pauseInput()
        restart(0)
    }

    /** True when the same recognizer should try again with its own microphone. */
    private fun soundEnded(words: Boolean, error: Int?): Boolean {
        val ended = gate.end(words, failed = error != null && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        main.removeCallbacks(noAnswer) // after end(), which is the last moment it can be posted
        if (ended == null) return false
        return ownSoundFor()?.let { sound.ended(it, ended, words, error) } == true
    }

    private fun restart(delay: Long = 350) {
        main.removeCallbacks(listenAgain)
        if (listenEnabled && !closed && !muted && !held && !speaking) main.postDelayed(listenAgain, delay)
    }

    fun mute(value: Boolean) {
        if (muted == value || closed) return
        muted = value
        // A reply that is still being written stops here. A complete one is read to its end.
        if (value && reading?.open == true) stopReading()
        // Unmuting is also how the user asks for another try after speech input stopped.
        if (value) { pauseInput(); closeMic() } else { micLost = false; ladder.reset(); if (speaking) listenOver() else restart() }
    }

    /** The user is on a call. An accessibility app would still hear them there, so stop listening and reading aloud. */
    fun hold(value: Boolean) {
        if (held == value || closed) return
        held = value
        if (value) {
            pauseInput()
            stopReading()
            closeMic()
        } else restart()
    }

    fun speak(text: String) = read(text, null)

    override fun begin(key: Any, text: String) = read(text, key)

    override fun add(key: Any, text: String) {
        main.post { reading?.takeIf { it.key === key && speaking }?.let { say(it, text) } }
    }

    override fun end(key: Any, rest: String) {
        main.post {
            val playing = reading?.takeIf { it.key === key && speaking } ?: return@post
            if (rest.isNotEmpty()) say(playing, rest)
            playing.end()
            if (playing.over) finished()
        }
    }

    override fun stop(key: Any) {
        main.post {
            if (closed || !speaking || reading?.key !== key) return@post
            pauseInput()
            stopReading(byUser = false)
            restart(0)
        }
    }

    private fun read(text: String, key: Any?) {
        main.post {
            checkPhone()
            if (closed || held || !Call.active) return@post // during a call the reply is only shown
            if (voiceReady && voiceTries > 0) voice?.let(::chooseVoice)
            noVoice?.let { reason ->
                Call.update { it.copy(error = reason) }
                return@post
            }
            // Another reply takes the place of one that was still being written.
            if (reading?.open == true) stopReading()
            speaking = true
            val until = if (Call.access.readOnly) 0 else gate.goOnUntil() ?: 0 // a private session works as before
            val before = if (until > 0) gate.moment() else emptyList()
            pauseInput()
            val playing = Reading((++generation).toString(), ReplySound(android.os.SystemClock::elapsedRealtime), key)
            reading = playing
            listenOver(until, before)
            say(playing, text, TextToSpeech.QUEUE_FLUSH)
            main.postDelayed({ if (speaking && reading === playing) { voice?.stop(); finished() } }, ReplyVoices.limit(rate))
        }
    }

    private fun say(playing: Reading, text: String, queue: Int = TextToSpeech.QUEUE_ADD) {
        val id = playing.next(text)
        if (voice?.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), queue, null, id) != TextToSpeech.SUCCESS) complete(id)
    }

    /** One part was read. While more of the reply is on its way this only waits. */
    private fun complete(id: String) {
        main.post {
            val playing = reading?.takeIf { !closed && speaking && it.part(id) != null } ?: return@post
            playing.read(id)
            if (playing.over) finished()
        }
    }

    private fun finished() {
        speaking = false
        learnEcho() // a session can end after this one reply
        val private = place?.private == true
        // Words that began just before the end are kept, except on a speaker, where they may be the reply's.
        if (private) gate.replyOver() else if (!gate.talkedOver) gate.pause()
        if (!gate.talkedOver) { reading = null; place = null }
        restart(if (private || gate.talkedOver) 0 else 350)
    }

    fun close() {
        closed = true
        learnEcho()
        cue.discard()
        main.removeCallbacksAndMessages(null)
        closeMic()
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
        ladder.works()
        notHeard.understood()
        offline = false
        if (gaveUp) Call.update { it.copy(error = Said.NONE) }
        gaveUp = false
    }

    private fun first(bundle: Bundle?) =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun canHear() = !closed && !muted && !held && !speaking && Call.active && !Call.state.value.muted

    private fun pauseInput() {
        main.removeCallbacks(listenAgain)
        cue.discard()
        interruptions.forget()
        gate.pause()
        main.removeCallbacks(noAnswer)
        Call.level.value = 0f
        if (cycles.draft != null) cycles.interrupt()
    }

    fun interrupt() {
        // A touch or typed text does not stop a reply, and must not stop listening for a voice over it either.
        if (speaking || cycles.draft == null && mic == null) return
        pauseInput()
        restart()
    }

    private fun failed(error: Int) {
        if (closed || muted || speaking) return
        follow(ladder.after(error), error)
    }

    private fun follow(next: RecognizerLadder.Next, error: Int) {
        when (next) {
            is RecognizerLadder.Next.Again -> restart(next.delay)
            RecognizerLadder.Next.Switch -> {
                cycles.interrupt()
                restart(0)
            }
            is RecognizerLadder.Next.Offline -> {
                gate.forget()
                restart(next.delay) // a voice starts it sooner
                // Nobody said that the internet is missing, so look whether that is still so.
                if (ladder.guessed) findInternet { there ->
                    if (there && ladder.guessed && !closed) {
                        ladder.found()
                        if (!muted && !speaking) { cycles.interrupt(); restart(0) }
                    }
                }
                if (!offline) {
                    offline = true
                    if (!notice(NotHeard.OFFLINE, true)) { gaveUp = true; Call.update { it.copy(error = NotHeard.OFFLINE) } }
                }
            }
            RecognizerLadder.Next.GiveUp -> {
                cycles.interrupt()
                closeMic()
                Call.level.value = 0f
                if (!ladder.maybeOffline(error)) return unavailable(error)
                findInternet { there ->
                    // The user muted, or something else started to listen meanwhile.
                    if (closed || muted || speaking || cycles.draft != null) return@findInternet
                    if (there) unavailable(error) else follow(ladder.lost(), error)
                }
            }
        }
    }

    private inner class Listener(private val cycle: SpeechDraft) : RecognitionListener {
        private val route = SpeechRoute(cycles, cycle, ::canHear) {
            it.sound = gate.sound() ?: ended?.let { at -> VoiceGate.Sound(null, at) }
            it.loud = gate.voice()?.takeIf { voice -> voice.loud > 0 }?.level
            // Words that may be the reply's own, or someone who could not be heard over the next one, get the long wait.
            val doubtful = interruptions.doubtful
            if (settled(it.request)) {
                heardOver = !doubtful && hearsOverReply()
                gate.judged(if (heardOver) replyAfter(it.request.text) else SentenceEnd.OPEN)
                onText(it)
            }
        }
        private val said = HeardWords()
        private var words = false
        private var most = 0 // words of the longest partial result
        private var heard = ""
        private var ended: Long? = null // when a recognizer with its own microphone heard the end

        override fun onPartialResults(partialResults: Bundle?) {
            val text = said.partial(first(partialResults), partialResults?.getStringArrayList(HeardWords.NEWEST)?.firstOrNull(),
                partialResults?.getBoolean(HeardWords.MARKED) == true, partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty(),
                partialResults?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
            route.partial(text)
            if (!text.isNullOrBlank()) { words = true; most = maxOf(most, text.trim().split(' ').size) }
            if (!route.hears()) return
            // Words that may be the reply's own never shorten the silence.
            val key = EarlyCue.key(text.orEmpty())
            if (gate.attached && key != heard) gate.words(if (interruptions.doubtful) SentenceEnd.OPEN else silenceAfter(key))
            heard = key
            if (!interruptions.doubtful) cue.partial(cycle, text)
        }

        /** The cycle is over without words. [own]: what was heard may be the reply's own voice. */
        private fun nothing(voice: VoiceGate.Voice?, own: Boolean) {
            if (!own && canHear() && !gate.goesOn && !gate.arm()) notHeard.ask(most, voice) { notice(NotHeard.SAID, false) }
        }

        override fun onResults(results: Bundle?) {
            checkPhone() // what was said into a phone call is no request
            val sent = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val here = !sent.firstOrNull().isNullOrBlank()
            val readings = if (here) sent else said.readings
            val text = said.result(if (interruptions.doubtful) sent.firstOrNull() else choose(readings, if (here) results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES) else said.scores))
            if (!route.result(text)) return
            val (voice, own) = gate.voice() to interruptions.doubtful
            if (text.isNullOrBlank()) settled(null)
            soundEnded(words || !text.isNullOrBlank(), error = null)
            // The final words have taken over a matching early request by now. Any other one is wrong.
            cue.discard()
            if (text.isNullOrBlank()) { ladder.works(); nothing(voice, own) } else understood()
            restart()
        }

        override fun onError(error: Int) {
            if (!route.error()) return
            val (voice, own) = gate.voice() to interruptions.doubtful
            if (words) interruptions.forget() else settled(null)
            cue.discard()
            if (soundEnded(words, error)) restart(0) else failed(error)
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) nothing(voice, own)
        }
        override fun onReadyForSpeech(params: Bundle?) { if (route.live) gate.ready() }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) { if (route.hears() && !gate.attached) Call.level.value = (rmsdB / 12).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (route.live) {
                Call.level.value = 0f
                ended = android.os.SystemClock.elapsedRealtime()
                gate.finish()
            }
            if (route.hears()) cue.speechEnded()
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
    private companion object {
        /** Services that ignored our sound. Kept while the app runs, so the next session need not find out again. */
        val ignoring = mutableSetOf<String>()
        /** Only the user hears these. */
        @SuppressLint("InlinedApi") // Plain numbers. Older versions of Android never report them.
        val PRIVATE = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
        /** A voice that was really removed must not cost a look before every reply. */
        const val VOICE_TRIES = 4
        val GOOGLE = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")
    }
}
