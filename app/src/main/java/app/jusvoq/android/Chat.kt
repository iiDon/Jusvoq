package app.jusvoq.android

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * One entry of the conversation, as the API wants it, and which model wrote it. [sources] are only for the screen.
 * [pictured] says that a picture was sent with it, never which one. [now] is the app's own line with the time.
 * [harder] asks for more reasoning from this turn on.
 */
class Turn(
    val content: JSONObject, val model: String?, val observation: String? = null, val sources: List<Source> = emptyList(),
    val pictured: Boolean = false, val now: String? = null, val harder: Boolean = false,
) {
    fun pictured(sent: Boolean) = Turn(content, model, observation, sources, sent, now, harder)
}

/**
 * The call without a voice: the user talks, a stronger text model hears the recording itself, works, and writes back.
 * The conversation is kept here word for word. Only old screens are thrown away, so it does not forget what was said.
 */
internal class Chat(
    private val scope: CoroutineScope,
    private val brain: ChatModel,
    private val agent: ChatHands,
    private val memory: ChatMemory,
    private val prefs: ChatSettings,
    private val speak: (String) -> Unit,
    private val trace: (String) -> Unit,
    private val pendingEnd: PendingEnd,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val listening: Listening = Listening.NONE,
    private val times: RequestTimes = RequestTimes.shared,
    /** Reads a reply while it is still being written. Without it every reply is read when it is complete. */
    private val parts: PartVoice? = null,
    private val hangUp: (PendingEnd.Ticket) -> Unit,
) {
    private class Said(
        val parts: JSONArray,
        val text: Deferred<String>,
        val command: ScrollContext.Attempt? = null,
        val contact: ContactRequest? = null,
        val speech: SpeechDraft.Final? = null,
        val early: Early? = null,
        val timing: RequestTiming? = null,
        /** Where things stood when the user asked. Only [tellDropped] reads them. */
        val presence: Any? = null,
        /** The user asked this before in the same words, and the phone knows how it was done. */
        val own: OwnWay? = null,
        /** [command] only opens results, and one of them should play. */
        val plays: Boolean = false,
        /** Goes on from the local request before it, "والبلوتوث". It does not correct that one, so it waits for it to end. */
        val adds: Boolean = false,
        val local: Local? = null,
        val mic: Long = Call.state.value.micGeneration,
    )

    /** What was on the screen while the user was still speaking. */
    private class Look(val window: Any, val screen: String, val jpeg: String?, val at: Long)

    /** A model request made from a partial transcript. It never acts: only [turn] runs tools, after the final words. */
    private class Early(val key: String, val words: String, val now: String?, val lines: Int, val look: Deferred<Look?>, val asked: ModelClock,
        /** Collects what arrives, without a voice. Only [turn] gives it one. */
        val live: LiveReply, val reply: Deferred<Result<Turn>?>) {
        fun cancel() { reply.cancel(); look.cancel() }
    }

    private val readOnly = agent.readOnly
    private val room = RoomTalk(clock)
    private val scrolls = ScrollContext(android.os.SystemClock::elapsedRealtime) {
        runCatching { PhoneControl.instance?.scrollWindow() }.getOrNull()
    }
    private val waiting = ArrayDeque<Said>()
    /** The local request that runs or just ran, which a short sentence can add to. */
    private class Local(val parts: JoinedRequest.Joined) { @Volatile var until = Long.MAX_VALUE }
    @Volatile private var local: Local? = null
    /** That request runs now, so an addition to it is no correction. */
    private var adding = false
    private val log = ArrayList<Line>() // this call so far
    private var work: Job? = null
    private var early: Early? = null
    private var cycle: Any? = null
    private var asked = 0 // early requests of this cycle
    @Volatile private var inputs = 0 // everything the user said, typed or stopped
    /** The last thing done was this one, so "that's wrong" means it. */
    @Volatile private var repeated: OwnWay? = null
    /** The reply that is being written or was written last. */
    @Volatile private var live: LiveReply? = null
    @Volatile private var reading: RequestTiming? = null // the request whose reply is about to be heard

    val busy get() = work?.isActive == true

    private fun words(t: String) = JSONObject().put("text", t)

    /**
     * [words] stopped changing but are not final. Look and ask the model now, so its answer may be ready in time.
     * Nothing here touches the phone. A private session never does this, and an utterance does it at most twice.
     * [talking]: the user may still be speaking, so these words are often not all. The last request is kept for later.
     */
    @Synchronized
    fun prepare(cycle: Any, words: String, talking: Boolean = false) {
        if (readOnly || !Call.active || busy || waiting.isNotEmpty() || !room.early) return
        val key = EarlyCue.key(words)
        val request = SpeechDraft.Prepared(words).withApps(agent.appNames)
        // Local commands need no model, and one word is rarely the whole request.
        if (request.question != null || request.pausedQuestion) return
        if (' ' !in key || request.stop || request.unfinished || request.repeat || request.command != null) return
        // The phone may handle this itself, so the name must not leave it yet.
        if (!prefs.guide && ContactRequest.expected(words)) return
        if (agent.ways?.find(words) != null || addition(words) != null) return
        // "الساعة ثمان الا ربع" only misses its "الصبح".
        if (talking && !prefs.guide && NumberRequest.begins(QuickRequest.normalized(words))) return
        if (cycle !== this.cycle) { this.cycle = cycle; asked = 0 }
        if (early?.key == key) return // offered again, now that the user is silent
        if (asked >= if (talking) MAX_EARLY - 1 else MAX_EARLY) return
        asked++
        dropEarly()
        val before = history()
        val lines = synchronized(log) { log.size }
        val now = agent.now()
        val look = scope.async {
            try {
                agent.window()?.let { window ->
                    val at = clock()
                    val screen = agent.seen()
                    val jpeg = if (needsLook(words, screen)) agent.picture() else null
                    Look(window, screen, jpeg, at).takeIf { agent.window() == window }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
        val asked = ModelClock(clock)
        val live = LiveReply(SILENT)
        early = Early(key, words, now, lines, look, asked, live, scope.async {
            look.await()?.let { seen ->
                try {
                    val user = userTurn(JSONArray().put(words(words)), seen.screen, now, Difficulty.hard(words))
                    asked.sent()
                    Result.success(withContext(asked + live) {
                        brain.chat(agent.systemPrompt(text = true), before + user, agent.tools(text = true), seen.jpeg, null)
                    }.also { asked.answered() })
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            }
        })
    }

    /** The words changed or the cycle ended. A request that the final words already took over is kept. */
    @Synchronized
    fun dropEarly() {
        early?.cancel()
        early = null
    }

    /** [words] as an addition to the local request that runs now or ran a moment ago. */
    private fun addition(words: String): JoinedRequest.Joined? =
        if (readOnly || prefs.guide) null else local?.takeIf { clock() < it.until }?.let { QuickRequest.more(words, it.parts, agent.appNames) }

    /** The reading to use of a sentence the recognizer heard in several ways. */
    fun choose(readings: List<String>, scores: FloatArray?): String? =
        if (readOnly || prefs.guide) readings.firstOrNull() else OtherHearing.choose(readings, scores, agent.appNames, busy)

    /** Pieces of silence that end a sentence with these partial words. */
    fun silenceAfter(words: String): Int {
        addition(words)?.let { return SentenceEnd.after(it.last.text, agent.appNames) }
        val wait = SentenceEnd.after(words, if (readOnly) AppNames.NONE else agent.appNames, prefs.guide, readOnly)
        if (wait != SentenceEnd.SETTLED) return wait
        // While something runs, "stop" means that, and it must not wait for "the music".
        if (busy && SpeechDraft.Prepared(words).stop) return SentenceEnd.COMPLETE
        // A task the phone repeats itself is as complete as its other commands. Words that sound unfinished still wait.
        return if (!readOnly && agent.ways?.find(words) != null) SentenceEnd.COMPLETE else wait
    }

    /** The same for a reply to these final words that is read aloud: never sooner than [SentenceEnd.SETTLED]. */
    fun replyAfter(words: String): Int = if (readOnly) SentenceEnd.OPEN else maxOf(SentenceEnd.SETTLED, silenceAfter(EarlyCue.key(words)))

    /** The first sound of the latest reply. */
    fun replyHeard() {
        reading?.heard()
        reading = null
    }

    /**
     * The user went on after a short pause. Waits for the rest of the sentence, but not for a noise that never ends.
     * With [quiet] it also waits until the pause is long enough to be the end.
     */
    private suspend fun awaitRest(quiet: Boolean = false) {
        val until = clock() + LONGEST_REST
        while ((if (quiet) listening.mayGoOn else listening.goesOn) && clock() < until) delay(40)
    }

    /**
     * Reading a reply closes the microphone, so it must not start over the rest of the user's sentence. When more words
     * came, they get their own reply and this one is only shown. A private reply also needs its screen until it starts.
     */
    private fun aloud(text: String, timing: RequestTiming?, guard: ReadOnlyTurn? = null) {
        fun start() {
            reading = timing?.also { it.replying() }
            speak(text)
        }
        if (!listening.tooSoon) return start()
        val before = inputs
        scope.launch {
            val until = clock() + LONGEST_REST
            while (listening.tooSoon && clock() < until) delay(40)
            if (inputs == before && Call.active && guard?.valid() != false) start()
        }
    }

    /** Hands the early work to the final words. Different words keep only the look. */
    private fun takeEarly(text: String): Early? {
        val ready = early ?: return null
        early = null
        if (busy || waiting.isNotEmpty()) { ready.cancel(); return null }
        if (ready.key != EarlyCue.key(text)) ready.reply.cancel()
        return ready
    }

    /** Recorded words are not known here, so they always get a picture. */
    private fun needsLook(words: String?, screen: String) = words == null || PictureRule.asks(words) || PictureRule.poor(screen)

    private fun userTurn(parts: JSONArray, screen: String, now: String?, harder: Boolean) = Turn(JSONObject().put("role", "user").put("parts", parts), null,
        (if (brain.keepsScreens) "[screen at this step, it replaces every earlier one]\n" else "[the screen now]\n") + screen, now = now, harder = harder)

    @Synchronized
    fun hear(pcm: ByteArray) {
        inputs++
        repeated = null
        dropEarly()
        pendingEnd.invalidate()
        LaunchWatch.cancelCurrent()
        scrolls.clear()
        val sound = java.util.Base64.getEncoder().encodeToString(Ears.wav(pcm))
        val part = JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", sound))
        add(Said(JSONArray().put(part), scope.async {
            val t = try { brain.transcribe(sound) } catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
            show(t)
            t
        }, timing = times.start(clock, null), presence = presence()))
    }

    fun ask(text: String) = accept(SpeechDraft.Prepared(text), null)

    internal fun ask(final: SpeechDraft.Final) = accept(final.request, final)

    @Synchronized
    private fun accept(words: SpeechDraft.Prepared, speech: SpeechDraft.Final?) {
        val request = if (readOnly) words else words.withApps(agent.appNames)
        val more = if (request.stop || request.unfinished || request.repeat || request.command != null || request.contact != null ||
            request.question != null || request.pausedQuestion) null else addition(request.text)
        if (speech == null || more != null || known(request)) room.attention(speech?.loud)
        // While something runs it can be a correction, and a sentence that trails off only gets a question back.
        else if (!busy && waiting.isEmpty() && (readOnly || !request.unfinished && request.contact == null) && !room.pass(request.text, speech.loud)) {
            dropEarly()
            trace("held back: a voice in the room")
            return
        }
        val timing = speech?.let { times.start(clock, it.sound) }
        inputs++
        pendingEnd.invalidate()
        val answer = if (readOnly) null else request.question?.let { agent.answer(it, prefs.english) }
        // Other new input is a correction: never answer a prompt for the superseded request.
        if (answer == null) LaunchWatch.cancelCurrent()
        val text = request.text
        repeated?.let { if (WayWords.wrong(text)) agent.ways?.forget(it) }
        // The time or the battery in between changes nothing about what was done.
        if (answer == null) repeated = null
        val ready = if (speech == null) null else takeEarly(text)
        dropEarly()
        show(text)
        if (request.stop) {
            ready?.cancel()
            stop()
            agent.stop()
            return
        }
        if (answer != null) {
            // It changes nothing, so running work goes on and is not corrected by it.
            ready?.cancel()
            if (!busy) scrolls.clear()
            timing?.answered()
            tell(text, answer, timing)
            return
        }
        if (!readOnly && (request.unfinished || request.pausedQuestion && !busy)) {
            // A trailing pause supersedes the queued command without authorizing a new action.
            ready?.cancel()
            stop()
            clarify(interrupted = false)
            return
        }
        if (more != null) {
            ready?.cancel()
            if (!busy) scrolls.clear()
            val all = Local(JoinedRequest.Joined(local?.parts?.parts.orEmpty() + more.parts, more.lines)).also { local = it }
            return add(Said(JSONArray().put(words(text)), scope.async { text }, ScrollContext.Attempt(more.command, null), speech = speech, timing = timing,
                presence = presence(), adds = true, local = all))
        }
        val command = if (readOnly) null else scrolls.begin(request, prefs.guide, busy)
        if (!readOnly && command == null && request.repeat) {
            ready?.cancel()
            clarify(busy)
            return
        }
        local = command?.takeIf { !it.repeat }?.let { QuickRequest.parts(text, agent.appNames) }?.let(::Local)
        val contact = if (readOnly || prefs.guide || busy) null else request.contact
        // The shipped shortcuts come first.
        val own = if (readOnly || prefs.guide || busy || command != null || contact != null) null else agent.ways?.find(text)
        add(Said(JSONArray().put(words(text)), scope.async { text }, command, contact, speech, ready, timing, presence(), own = own, plays = command != null && request.plays, local = local))
    }

    /** The phone understands it by itself, so it was meant for the phone. "Call your mother" is also said in a room. */
    private fun known(request: SpeechDraft.Prepared) = request.stop || !readOnly && (request.question != null || request.command != null || request.repeat ||
        agent.ways?.find(request.text) != null)

    /** The user touched the island or the microphone button. */
    fun attention() = room.attention()

    /** What the turn that just ended says about who was talking. Only spoken requests that went to the model count. */
    private fun judge(heard: List<Said>, done: List<String>, broken: List<String>, reply: String) {
        // A session without any replies always ends like this.
        if (prefs.silent || heard.isEmpty() || heard.any { it.speech == null || it.command != null || it.contact != null || it.own != null }) return
        val loud = heard.last().speech?.loud
        if (SILENT !in reply || done.isNotEmpty() || broken.isNotEmpty()) return room.answered(loud, asks = reply.trimEnd().lastOrNull().let { it == '?' || it == '؟' })
        if (room.silent(loud)) notice(RoomTalk.WAITS, always = true, read = false)
    }

    /** Said, shown and kept like any other reply, so a follow-up question makes sense. */
    private fun tell(question: String, answer: String, timing: RequestTiming?) {
        val lines = listOf(Line(true, question), Line(false, answer))
        synchronized(log) { log += lines }
        // Saving encrypts and writes a file.
        scope.launch { memory.add(lines) }
        if (prefs.silent || !Call.active) return
        if (!prefs.quiet) aloud(answer, timing)
        Call.endLine()
        Call.transcript(false, answer)
        Call.endLine()
    }

    private fun presence() = if (readOnly) agent.presence() else null

    private fun clarify(interrupted: Boolean) {
        if (!Call.active) return
        val reply = QuickRequest.clarification(prefs.english, prefs.quiet, prefs.silent, interrupted) ?: return
        room.answered(null, asks = true)
        if (reply.speak) aloud(reply.text, null)
        Call.endLine()
        Call.transcript(false, reply.text)
        Call.endLine()
    }

    /** About the hearing itself, so it is no part of the conversation. False when it was not shown. */
    fun notice(said: app.jusvoq.android.Said, always: Boolean, read: Boolean = true): Boolean {
        if (!Call.active || prefs.silent && !readOnly || !always && busy) return false
        val text = if (prefs.english) said.en else said.ar
        if (read && !readOnly && !prefs.quiet && !busy) aloud(text, null)
        Call.endLine()
        Call.transcript(false, text)
        Call.endLine()
        return true
    }

    private fun show(t: String) {
        trace("heard: $t")
        if (t.isBlank()) return
        Call.endLine()
        Call.transcript(true, t)
        Call.endLine()
    }

    /** Something said during the work joins the next step, so the user can correct it on the way. */
    @Synchronized
    private fun add(s: Said) {
        waiting.addLast(s)
        live?.replaced() // a complete one is not affected
        if (!busy) work = scope.launch { answer() }
    }

    /** An addition to the local request that was just taken stays, for a turn of its own. */
    @Synchronized
    private fun next(heard: List<Said>): Said? {
        adding = local != null && heard.singleOrNull()?.local != null
        return if (adding && waiting.firstOrNull()?.adds == true) null else waiting.removeFirstOrNull()
    }

    @Synchronized
    private fun corrected() = waiting.any { !it.adds || !adding }

    /** The local request did not work, so what was added to it is not run by itself either. The model gets those words. */
    @Synchronized
    private fun unjoin() {
        adding = false
        local = null
        val all = waiting.map { s -> if (s.adds) Said(s.parts, s.text, speech = s.speech, timing = s.timing, presence = s.presence, mic = s.mic) else s }
        waiting.clear()
        waiting.addAll(all)
    }

    /** True when nothing new was said and the work may end. Same lock as [add], so no sentence falls between. */
    @Synchronized
    private fun rest(): Boolean = waiting.isEmpty().also { if (it) work = null }

    @Synchronized
    fun stop() {
        inputs++ // a reply that still waits to be read is not wanted any more
        live?.withdraw()
        pendingEnd.invalidate()
        LaunchWatch.cancelCurrent()
        scrolls.clear()
        dropEarly()
        waiting.forEach { it.early?.cancel() }
        waiting.clear()
        local = null
        work?.cancel()
        work = null
    }

    private fun phase(from: Phase, to: Phase) = Call.update { if (it.phase == from) it.copy(phase = to) else it }

    private suspend fun answer() {
        do {
            val heard = ArrayList<Said>()
            val done = ArrayList<String>()
            val sources = ArrayList<Source>()
            val guard = agent.readOnlyGuard()
            // What was already read of replies that then broke off.
            val broken = ArrayList<String>()
            var reply = ""
            var dropped = false
            var ended = false // by the model or the phone, not by an error
            live = null
            try {
                phase(Phase.Listening, Phase.Acting)
                reply = turn(heard, done, guard, sources, broken)
                ended = true
            } catch (e: CancellationException) {
                done += "stopped by the user before it was finished"
                throw e
            } catch (e: ActionFailed) {
                reply = if (prefs.english) "Could not finish: ${e.message}" else "ما قدرت أكمل: ${e.message}"
            } catch (e: Exception) {
                reply = if (prefs.english) "Request failed. Check the provider settings." else "صار خطأ: ${e.javaClass.simpleName}"
            } finally {
                heard.forEach { it.early?.cancel() }
                phase(Phase.Acting, Phase.Listening)
                withContext(NonCancellable) { dropped = !keep(heard, done, reply, guard, sources, broken) }
            }
            if (dropped) heard.lastOrNull()?.let { tellDropped(it, currentCoroutineContext().job) }
            else if (ended) judge(heard, done, broken, reply)
        } while (!rest())
    }

    /** One request from start to end: think, act, look, until the model writes its answer. [sources] gets what the answer cites. */
    private suspend fun turn(
        heard: MutableList<Said>, done: MutableList<String>, guard: ReadOnlyTurn?, sources: MutableList<Source>, broken: MutableList<String>,
    ): String {
        fun dispatch() {
            if (BuildConfig.DEBUG) heard.lastOrNull()?.speech?.firstDispatch { ms, reused ->
                StepTrace.dispatched()
                android.util.Log.d("Jusvoq", "Speech final to first tool: ${ms}ms, prepared=$reused")
            }
        }
        val now = ArrayList<Turn>()
        fun listen(parts: JSONArray) {
            while (true) {
                val s = next(heard) ?: break
                // A queued correction supersedes a repeat. Never pass the fragment to the model.
                if (s.command?.repeat == true && (heard.isNotEmpty() || corrected())) continue
                heard += s
                for (i in 0 until s.parts.length()) parts.put(s.parts.get(i))
            }
        }
        val first = JSONArray()
        listen(first)
        // The phone would act at once. When the user is still talking, the model gets the whole sentence instead.
        if (heard.any { it.command != null || it.contact != null || it.own != null }) {
            awaitRest()
            if (corrected()) listen(first)
        }
        val timing = heard.lastOrNull()?.timing
        // Said when the phone opened the results, but no model can be reached to choose one.
        var opened: String? = null
        var searched = false
        var found: String? = null
        heard.singleOrNull()?.command?.let { attempt ->
            val request = heard.single()
            fun stands() = !corrected() && if (request.adds) !prefs.guide else scrolls.valid(attempt, prefs.guide)
            val lines = JoinedRequest.lines(attempt.line)
            if (lines.size > 1) {
                val run = several(lines, done) { first ->
                    if (if (first) !stands() else corrected() || prefs.guide) throw ActionFailed("Shortcut expired")
                    if (first) { dispatch(); timing?.acting() }
                }
                if (run.note == null) {
                    if (run.all) { timing?.acted(); request.local?.until = clock() + ADD_MS } else unjoin()
                    return run.reply
                }
                unjoin()
                listen(first)
                opened = run.reply
                first.put(words(run.note))
                return@let
            }
            if (attempt.repeat && !scrolls.valid(attempt, prefs.guide)) {
                clarify(corrected())
                return SILENT
            }
            val line = attempt.line
            val plays = request.plays
            val sound = if (plays) PlayProof.before(agent.player) else null
            val result = withContext(ChatInputGuard({ awaitRest() }, ::corrected)) {
                agent.shortcut(attempt) {
                    // Recheck after acquiring the action lock. A correction can arrive while queued.
                    if (!stands()) throw ActionFailed("Shortcut expired")
                    dispatch()
                    timing?.acting()
                }
            }
            val ok = result.optBoolean("ok")
            if (ok) timing?.acted()
            val receipt = result.optJSONArray("done")?.optString(0).orEmpty()
            val error = result.optString("error")
            scrolls.finish(attempt, ok && !prefs.guide && attempt.verified(receipt))
            done += LocalReply.note(line, receipt, if (ok) null else error)
            if (ok) request.local?.until = clock() + ADD_MS else if (!corrected()) unjoin()
            if (corrected()) return if (ok) SILENT else ""
            val why = error.removePrefix("$line: ")
            if (why.startsWith(HandedOver.START)) {
                // The model goes on from the page that is open now, and knows what was already done.
                listen(first)
                first.put(words("[from the app, not the user: it ran \"${line.replace('"', '\'')}\" for this request. $why Continue from the screen below.]"))
                return@let
            }
            if (ok && plays && AppLinks.opened(receipt)) {
                opened = LocalReply.done(line, receipt, prefs.english)
                searched = true
                found = results(try { Lines.parse(line).text } catch (_: BadLine) { "" })
                first.put(words("[from the app, not the user: it ran \"${line.replace('"', '\'')}\" for this request. $receipt. Nothing was pressed. " +
                    "Click the best match below now with finishes=true, not an ad or a Short that does not match.]"))
                return@let
            }
            if (ok) AppLinks.player(receipt)?.let { label ->
                if (sound?.started { !corrected() } == true) {
                    done += "media sound started"
                    return AppLinks.playing(label).let { if (prefs.english) it.en else it.ar }
                }
                if (corrected()) return SILENT
            }
            // An opened page or app is its own answer. A flashlight or a volume may not be visible.
            if (ok) return LocalReply.done(line, receipt, prefs.english) ?: SILENT
            return SettingsNavigation.failureReply(line, error, prefs.english)
                ?: LocalReply.failed(line, error, prefs.english)
                ?: if (prefs.english) "I couldn't verify that step."
                else "ما قدرت أتأكد من تنفيذ الخطوة."
        }
        heard.singleOrNull()?.contact?.let { request ->
            val failure = try {
                val reached = agent.reach(request) {
                    // The contacts take a moment to read. A correction can arrive meanwhile.
                    if (corrected() || prefs.guide) throw ActionFailed("Shortcut expired")
                    dispatch()
                    timing?.acting()
                }
                if (!reached) return@let
                timing?.acted()
                null
            } catch (e: ActionFailed) { e.message.orEmpty() }
            done += LocalReply.contactNote(request, failure == null)
            if (corrected()) return if (failure == null) SILENT else ""
            return LocalReply.contact(request, failure, prefs.english) ?: SILENT
        }
        heard.singleOrNull()?.own?.let { own ->
            repeated = own
            val why = try {
                val said = withContext(ChatInputGuard({ awaitRest() }, ::corrected)) {
                    checkNotNull(agent.ways).replay(own, prefs.english) {
                        if (corrected() || prefs.guide) throw ActionFailed("Shortcut expired")
                        dispatch()
                        timing?.acting()
                    }
                }
                timing?.acted()
                done += "the phone repeated this task the way it was done before: done"
                return if (corrected()) SILENT else said ?: SILENT
            } catch (e: ActionFailed) { e }
            done += "the phone began to repeat this task the way it was done before: blocked or unverified"
            if (corrected()) return ""
            if (why !is HandedOver) return LocalReply.failed("open ", why.message.orEmpty(), prefs.english).orEmpty()
            first.put(words("[from the app, not the user: ${why.message} Continue from the screen below.]"))
        }
        /** Everything asked so far in this request, or null when a part of it is a recording. */
        fun asked(): String? = heard.map { s -> (0 until s.parts.length()).map { s.parts.getJSONObject(it).optString("text") } }.flatten()
            .takeIf { all -> all.none(String::isEmpty) }?.joinToString("\n")
        // Only a request of its own can be learned, never what is left of another route or a recording.
        val trail = heard.singleOrNull()?.takeIf { !readOnly && it.command == null && it.contact == null && it.own == null }
            ?.let { asked() }?.let { agent.ways?.trail(it) }
        val screen = found ?: agent.seen()
        StepTrace.mark("read")
        // Early work counts only when the same window still shows exactly the same elements.
        val ready = heard.singleOrNull()?.takeIf { it.own == null }?.early
        val look = ready?.look?.await()?.takeIf { it.window == agent.window() && it.screen == screen }
        val age = look?.let { clock() - it.at } ?: Long.MAX_VALUE
        val shot = look?.jpeg.takeIf { age < 3_000 }
        val reply = ready?.reply?.takeIf {
            age < 10_000 && ready.key == EarlyCue.key(first.optJSONObject(0)?.optString("text").orEmpty()) &&
                ready.lines == synchronized(log) { log.size } && !(it.isCompleted && (it.isCancelled || it.await()?.isSuccess != true))
        }
        // An early answer continues from exactly what the model was sent: the same words and time.
        now += if (ready != null && reply != null) userTurn(JSONArray().put(words(ready.words)), screen, ready.now, Difficulty.hard(ready.words)).pictured(look?.jpeg != null)
            else userTurn(first, screen, agent.now(), Difficulty.hard(asked().orEmpty()))
        var harder = now.last().harder
        var shown = screen
        var wanted = !readOnly && needsLook(asked(), screen)
        var picture: String? = null
        var lastStep = ""
        var acted = 0
        val system = agent.systemPrompt(text = true)
        val tools = agent.tools(text = true)
        val toolScope = ToolScope(tools)
        val before = if (readOnly) emptyList() else history()
        // One user request. A call that already ran here never runs again, even if a gateway sends it back.
        val completed = CompletedCalls()
        // Said when the model cannot be reached because of what it just switched off.
        var cut: String? = null
        // The last pages cited for this request. An answer after a tool step may rest on the search before it.
        var cited = emptyList<Source>()
        for (step in 1..40) {
            val revision = pendingEnd.snapshot()
            // A private session never shares a picture, whatever the hands would offer.
            val early = if (step == 1) reply else null
            val request = if (early != null) ready!!.asked else ModelClock(clock)
            // An early answer gets its voice only here, after every check above said that it may be used. One that is complete needs none.
            val live = parts?.takeIf { guard == null && !readOnly && !prefs.quiet && !prefs.silent && early?.isCompleted != true }?.let { voice ->
                val timing = heard.lastOrNull()?.timing
                val before = inputs // no lock here: the one who corrects holds it already
                (if (early != null) ready!!.live else LiveReply(SILENT)).also { reply ->
                    this.live = reply
                    if (early != null) reply.giveUp = { early.cancel() }
                    reply.adopt(voice, { Call.active && inputs == before && !listening.tooSoon }) { reading = timing?.also { it.replying() } }
                }
            }
            this.live = live
            val out = try {
                early?.await()?.getOrThrow() ?: run {
                    val jpeg = if (readOnly || !wanted) null else picture ?: shot.takeIf { step == 1 } ?: agent.picture()
                    picture = null
                    StepTrace.mark("picture")
                    now[now.lastIndex] = now.last().pictured(jpeg != null)
                    request.sent()
                    if (live == null || early != null) withContext(request) { brain.chat(system, before + now, tools, jpeg, guard) }.also { request.answered() }
                    else coroutineScope {
                        val asking = async(request + live) { brain.chat(system, before + now, tools, jpeg, null) }
                        live.giveUp = { asking.cancel() }
                        asking.await().also { request.answered() }
                    }
                }
            } catch (e: CancellationException) {
                if (live?.started == true) broken += live.spoken + CUT
                currentCoroutineContext().ensureActive()
                // Only the new words ended it, and they are answered next.
                if (live?.gaveUp != true) throw e
                null
            } catch (e: Exception) {
                live?.withdraw()
                if (live?.started == true) broken += live.spoken + if (live.cut) CUT else BROKE
                return cut ?: opened?.takeIf { acted == 0 } ?: throw e
            } finally { heard.lastOrNull()?.timing?.model(request, early != null, brain.onPlan) }
            awaitRest()
            guard?.requireCurrent()
            // A correction during inference supersedes every pending tool, including hang-up.
            if (out == null || corrected()) {
                live?.withdraw()
                if (live?.started == true) {
                    if (out != null) broken += live.spoken + CUT
                    // The model must know what the user already heard.
                    now += Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(words(live.spoken + CUT))), null)
                }
                trail?.spoil(WayTrail.Why.CORRECTED)
                cited = emptyList()
                val updated = JSONArray()
                listen(updated)
                shown = agent.seen()
                wanted = !readOnly && needsLook(asked(), shown)
                val more = !harder && Difficulty.hard(asked().orEmpty())
                harder = harder || more
                now += Turn(JSONObject().put("role", "user").put("parts", updated), null,
                    "[updated request, use the current screen]\n" + shown, harder = more)
                continue
            }
            now += out
            if (out.sources.isNotEmpty()) cited = out.sources
            val parts = out.content.optJSONArray("parts") ?: JSONArray()
            val all = (0 until parts.length()).map(parts::getJSONObject)
            val calls = all.mapNotNull { it.optJSONObject("functionCall") }
            val text = all.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
            if (calls.isNotEmpty() && live != null) {
                live.withdraw()
                if (live.started) broken += live.spoken + if (live.cut) CUT else BROKE
            }
            val back = JSONArray()
            val accepted = toolScope.accepts(calls)
            if (accepted && calls.singleOrNull()?.optString("name") == "end_call") {
                awaitRest(quiet = true)
                currentCoroutineContext().ensureActive()
                pendingEnd.schedule(revision, null, guard)?.let(hangUp)
                sources += cited
                return text
            }
            // The model chose every call from the same screen. They run in order until one fails or needs reading.
            val steps = ReplySteps()
            var stands = true
            var unseen = false
            var last: JSONObject? = null
            val results = ArrayList<JSONObject>()
            var sound: PlayProof? = null
            var missed = false
            var seen: String? = null
            for ((index, c) in calls.withIndex()) {
                val call = ToolCall(c.optString("id"), c.optString("name"), c.optJSONObject("args") ?: JSONObject())
                val result = if (!accepted) {
                    JSONObject().put("ok", false).put("error",
                        "No tools ran. Use only the offered tools and request end_call separately.")
                } else if (stands && !corrected()) {
                    if (completed.has(call)) CompletedCalls.refusal() else {
                        dispatch()
                        steps.last = index == calls.lastIndex
                        val action = call.name in ACTIONS
                        if (action) heard.lastOrNull()?.timing?.acting()
                        if (steps.last && finishingPress(call) && agent.player?.media(PlayProof.app(shown)) == true) sound = PlayProof.before(agent.player)
                        withContext(ChatInputGuard({ awaitRest() }, ::corrected) + steps + (trail ?: EmptyCoroutineContext)) { agent.run(call) }
                            .also {
                                completed.add(call)
                                if (action && it.optBoolean("ok")) heard.lastOrNull()?.timing?.acted()
                            }
                    }
                } else JSONObject().put("ok", false).put("error", "Not executed. Review the latest request and screen before choosing another step.")
                stands = stands && nextStepStands(call.name, result)
                if (call.name !in LEARNED) trail?.spoil(WayTrail.Why.OTHER_ACTION) else if (!result.optBoolean("ok")) trail?.spoil(WayTrail.Why.FAILED_STEP)
                if (result.has("screen")) unseen = false
                else if (!steps.last && call.name in setOf("act", "settings") && result.optBoolean("ok")) unseen = true
                last = result
                results += result
                result.optJSONArray("done")?.let { ran -> (0 until ran.length()).map(ran::optString).lastOrNull(Ways::offline)?.let { cut = Ways.said(it, prefs.english) } }
                missed = missed || StepResult.missed(result)
                if (result.has("screen")) seen = result.optString("screen")
                trace("${call.name} ${call.args} -> ${result.toString().take(500)}")
                done += "${call.name} ${call.args.toString().take(120)}: ${result.optString("error").ifEmpty { result.optJSONArray("done")?.join(", ") ?: result.optString("element", "ok") }.take(160)}"
                val r = JSONObject().put("name", call.name).put("response", result)
                if (call.id.isNotEmpty()) r.put("id", call.id)
                back.put(JSONObject().put("functionResponse", r))
            }
            if (results.any { r -> r.optJSONArray("done")?.let { ran -> (0 until ran.length()).any { AppLinks.opened(ran.optString(it)) } } == true }) searched = true
            closing(calls, results, shown, step, acted, asked(), searched, sound)?.takeIf { accepted && !corrected() }?.let {
                learn(trail, it)
                return it
            }
            if (calls.indices.any { calls[it].optString("name") in ACTIONS && results[it].optBoolean("ok") }) acted++
            // Waiting for the sound took a moment, and the page may have gone on.
            if (sound != null && last?.has("screen") == true) seen = last?.optString("screen")
            // The reply ended early after a step that skipped its look, or no step reads the screen, like a search that found its
            // target. The model must still see where it got to: old screens never pass for the current one.
            if (unseen || seen == null && !readOnly && last != null) seen = agent.seen().also { last?.put("screen", it) }
            // The model asked to see it, so take the picture now and say so when there is none.
            val asksPicture = !readOnly && calls.any { it.optString("name") == "screen" && it.optJSONObject("args")?.optBoolean("picture") == true }
            if (asksPicture && !corrected()) {
                picture = agent.picture()
                if (picture == null) last?.put("picture", "none, it could not be taken. Say so instead of guessing how anything looks.")
            }
            val count = heard.size
            listen(back)
            val corrected = heard.size > count
            if (corrected) {
                cited = emptyList()
                trail?.spoil(WayTrail.Why.CORRECTED)
            }
            // The same step again with the same screen after it leads nowhere.
            val thisStep = calls.joinToString { it.optString("name") + it.optJSONObject("args") }
            val stuck = calls.isNotEmpty() && thisStep == lastStep && seen == shown
            lastStep = thisStep
            shown = seen ?: shown
            // A picture that was just refused is not tried again: the model was told that there is none.
            wanted = !readOnly && if (asksPicture && !corrected) picture != null
                else !corrected && (missed || stuck) || needsLook(asked(), shown)
            val more = !readOnly && !harder && (!corrected && (missed || stuck) || corrected && Difficulty.hard(asked().orEmpty()))
            harder = harder || more
            if (back.length() == 0) {
                if (text.isNotEmpty() || step >= 3) {
                    sources += cited
                    learn(trail, text)
                    return text
                }
                back.put(words("[no answer arrived: continue, or write your reply]"))
            }
            now += Turn(JSONObject().put("role", "user").put("parts", back), null, harder = more)
        }
        return if (prefs.english) "Stopped after 40 steps" else "وقفت بعد 40 خطوة وما اكتملت المهمة"
    }

    /** The request ended well, so its steps may be worth keeping. After the reply, because it looks once more and writes a file. */
    private fun learn(trail: WayTrail?, reply: String) {
        if (trail == null || trail.spoiled) return
        val before = inputs
        val said = reply.replace(SILENT, "")
        if (trail.keeps) scope.launch { if (inputs == before && Call.active) agent.ways?.learn(trail, said) }
        else agent.ways?.hint?.takeIf { it.due(trail, said) }?.let { hint ->
            scope.launch {
                delay(WaysHint.AFTER_MS)
                // Not in the middle of something new. Then the next repeat brings it.
                if (inputs == before && !prefs.guide && notice(WaysHint.SAID, always = false, read = false)) hint.done()
            }
        }
    }

    /**
     * The words that end the turn without another model request, or null. Only when the model said that this reply finishes the
     * request, its words agree, and the app itself verified the result of every command in it. [acted]: how many replies before it did
     * something. [searched]: the results of a search were opened, which also opened their app. [sound]: see [PlayProof], for a last press.
     */
    private suspend fun closing(calls: List<JSONObject>, results: List<JSONObject>, before: String, step: Int, acted: Int, words: String?,
        searched: Boolean, sound: PlayProof?): String? {
        if (readOnly || words == null || calls.isEmpty() || results.size != calls.size || results.any { !it.optBoolean("ok") }) return null
        if (calls.last().optJSONObject("args")?.opt("finishes") != true) return null
        val lines = calls.flatMap { call ->
            val args = call.optJSONObject("args") ?: return null
            when (call.optString("name")) {
                "act" -> args.optJSONArray("lines")?.let { all -> (0 until all.length()).map { all.optString(it).trim() } } ?: return null
                "settings" -> listOf("settings " + args.optString("target").lowercase().trim())
                else -> return null
            }
        }
        // More parts than steps, or a question: something is left to do or to say. Several commands are as many steps, but then a
        // reply before them that only looked around is none.
        val most = (if (lines.size == 1) step else acted + lines.count { !it.startsWith("wait") }) +
            if (sound != null && searched && opens.containsMatchIn(Rules.norm(words))) 1 else 0
        if (Difficulty.parts(words) > most || '?' in words || '؟' in words) return null
        val receipts = results.flatMap { r -> r.optJSONArray("done")?.let { done -> (0 until done.length()).map(done::optString) }.orEmpty() }
        StepResult.closing(lines, receipts, results.last(), before, prefs.english, SILENT)?.let { return it }
        return played(lines, receipts, results.last(), before, sound ?: return null)
    }

    /** [reply]: what to say. With a [note] the model goes on, and [reply] is only for when none can be reached. */
    private class Several(val reply: String, val all: Boolean = false, val note: String? = null)

    /** Runs the complete requests of one sentence in order. The first that fails ends it, and so does anything new the user says. */
    private suspend fun several(lines: List<String>, done: MutableList<String>, before: (first: Boolean) -> Unit): Several {
        val said = ArrayList<String>()
        val receipts = ArrayList<String>()
        for ((i, line) in lines.withIndex()) {
            // The user may be saying "no, leave it on".
            if (i > 0) awaitRest()
            val rest = lines.drop(if (i > 0 && corrected()) i else i + 1)
            fun left() { rest.forEach { done += "$it: not run" } }
            if (i > 0 && corrected()) { left(); return Several("") }
            val result = withContext(ChatInputGuard({ awaitRest() }, ::corrected)) {
                agent.shortcut(ScrollContext.Attempt(line, null)) { before(i == 0) }
            }
            val error = result.optString("error")
            val receipt = result.optJSONArray("done")?.optString(0).orEmpty()
            if (result.optBoolean("ok")) {
                done += LocalReply.note(line, receipt, null)
                receipts += receipt
                said += LocalReply.part(line, receipt, prefs.english)
                continue
            }
            done += LocalReply.note(line, receipt, error)
            left()
            if (corrected()) return Several("")
            val why = error.removePrefix("$line: ")
            val failed = SettingsNavigation.failureReply(line, error, prefs.english) ?: LocalReply.failed(line, error, prefs.english)
                ?: if (prefs.english) "I couldn't verify the next step." else "ما قدرت أتأكد من تنفيذ الخطوة اللي بعدها."
            val reply = (said + failed).joinToString(" ")
            // Only the user can unlock the phone or answer a permission question.
            if (why == PhoneControl.LOCKED || why.startsWith(PhoneControl.PROMPT_START)) return Several(reply)
            fun quoted(line: String) = "\"${line.replace('"', '\'')}\""
            return Several(reply, note = "[from the app, not the user: for this request the phone " +
                (if (i == 0) "has done nothing yet. " else "already ran " + receipts.indices.joinToString { "${quoted(lines[it])} (${receipts[it]})" } + ". Do not repeat that. ") +
                "${quoted(line)} did not work: $why " + (if (rest.isEmpty()) "" else "Not run yet: ${rest.joinToString(transform = ::quoted)}. ") + "Continue from the screen below.]")
        }
        return Several((said + listOfNotNull(LocalReply.offline(receipts, prefs.english))).joinToString(" "), all = true)
    }

    private fun finishingPress(call: ToolCall) = call.name == "act" && call.args.opt("finishes") == true &&
        call.args.optJSONArray("lines")?.let { it.optString(it.length() - 1).trim().startsWith("click ") } == true

    /** The last command was a press that started playback in the same app. An ad is not what was asked for. */
    private suspend fun played(lines: List<String>, receipts: List<String>, result: JSONObject, before: String, sound: PlayProof): String? {
        if (lines.size != receipts.size) return null
        val title = PlayProof.title(receipts.last()) ?: return null
        val earlier = if (lines.size == 1) "" else
            StepResult.closing(lines.dropLast(1), receipts.dropLast(1), result, before, prefs.english, SILENT) ?: return null
        val started = sound.started { !corrected() }
        if (corrected()) return null
        val page = agent.seen()
        result.put("screen", page)
        if (!started || PlayProof.app(page) != PlayProof.app(before)) return null
        if (PlayProof.ad(page, before)) {
            result.put("playback", "sound started, but the page shows an ad")
            return null
        }
        return listOf(earlier.replace(SILENT, ""), PlayProof.said(title, prefs.english)).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** The page of results. The search field shows the [words] before any result does, so that one line is given a moment more. */
    private suspend fun results(words: String): String {
        repeat(RESULTS_LOOKS) {
            val page = agent.seen()
            if (corrected() || page.lineSequence().count { AppLinks.shows(words, it) } > 1) return page
            delay(RESULTS_MS)
        }
        return agent.seen()
    }

    /** The user stopped [spoken] before its end, so the model must not take all of it as heard. A private session keeps no log. */
    fun cutShort(spoken: String): Unit = synchronized(log) {
        val live = live
        live?.stoppedByUser()
        val last = log.lastOrNull() ?: return
        val text = Call.plain(last.text)
        if (!last.fromUser && !last.text.endsWith(CUT) && (text.endsWith(spoken) || live?.started == true && live.spoken.startsWith(spoken) && text.endsWith(live.spoken))) log[log.lastIndex] = last.copy(text = last.text + CUT)
    }

    private fun history(): List<Turn> = synchronized(log) {
        log.takeLast(80).map {
            Turn(JSONObject().put("role", if (it.fromUser) "user" else "model").put("parts", JSONArray().put(words(it.text))), null)
        }
    }

    /**
     * The guard ended a private request, so say so in fixed words. They carry nothing from the screen, the app or
     * the model, and private lines are never sent or saved. Silent when the user stopped, replaced or muted it,
     * and when the phone was locked or the session ended at any time since the request.
     * Same lock as [add] and [stop], so neither can slip in between the checks and the words.
     */
    @Synchronized
    private fun tellDropped(request: Said, turn: Job) {
        if (!turn.isActive || waiting.isNotEmpty() || !Call.active) return
        if (request.mic != Call.state.value.micGeneration) return
        if (request.presence == null || request.presence !== agent.presence()) return
        val text = if (prefs.english) DROPPED_EN else DROPPED_AR
        if (!prefs.quiet && !prefs.silent) aloud(text, null)
        Call.endLine()
        Call.transcript(false, text)
        Call.endLine()
    }

    /** False when the guard dropped the request, so nothing was kept or shown. */
    private suspend fun keep(heard: List<Said>, done: List<String>, reply: String, guard: ReadOnlyTurn?, sources: List<Source>,
        broken: List<String>): Boolean {
        // Same check as below, before anything is said.
        if (guard?.valid() == false) return false
        val silent = reply.isBlank() || SILENT in reply
        val aloud = !silent && !prefs.quiet && !prefs.silent && Call.active
        // Speak first: a transcription can take seconds, and saving encrypts and writes a file.
        val live = live
        if (!aloud) live?.withdraw()
        else if (live?.finish(Call.plain(reply)) != true) aloud(Call.plain(reply), heard.lastOrNull()?.timing, guard)
        val said = heard.mapNotNull { s -> runCatching { withTimeoutOrNull(4000) { s.text.await() } }.getOrNull() }
            .filter { it.isNotBlank() }.joinToString(" ")
        // Waiting for a transcription can outlive the protected window.
        if (guard?.valid() == false) return aloud // what was already said was not dropped
        if (silent && broken.isEmpty() && (said.isEmpty() || done.isEmpty())) return true
        val did = if (done.isEmpty()) "" else "(what you did: " + done.takeLast(12).joinToString("; ") + ") "
        val mine = (broken + if (silent) "" else reply).filter { it.isNotEmpty() }.joinToString("\n")
        // Under the same lock as [cutShort], so a reply stopped just now is marked in one of the two places.
        if (!readOnly) synchronized(log) {
            log += listOf(Line(true, said.ifEmpty { "(not clear)" }), Line(false, did + mine + if (live?.cut == true && !silent) CUT else ""))
        }
        // The user heard these words, so they also stay readable.
        if (broken.isNotEmpty() && !prefs.silent && Call.active) for (part in broken) {
            Call.endLine()
            Call.transcript(false, part.removeSuffix(CUT).removeSuffix(BROKE) + " …")
            Call.endLine()
        }
        val shown = !silent && (readOnly || !prefs.silent) && Call.active
        if (shown) {
            trace("said: $reply")
            Call.endLine()
            Call.transcript(false, reply, sources)
            Call.endLine()
        }
        if (!readOnly) memory.add(listOf(Line(true, said), Line(false, mine.ifEmpty { if (SILENT in reply) "(done)" else "(stopped)" })))
        if (!shown) return true
        if (!readOnly && prefs.drawing && prefs.quiet && (reply.length > 110 || '\n' in reply)) runCatching { agent.write(reply) }
        return true
    }

    internal companion object {
        private const val SILENT = "[silent]"
        private const val MAX_EARLY = 2
        private const val RESULTS_MS = 400L
        /** How long after a local request a short sentence can still add to it. */
        private const val ADD_MS = 6_000L
        /** On a slow connection the list took up to three seconds more, and a request to the model takes longer than that. */
        private const val RESULTS_LOOKS = 8
        /** "Open YouTube, search for …": the search opens the app too. */
        private val opens = Regex("^(?:\\S+ ){0,3}(?:open|launch|افتح|افتحي)(?= )")
        private const val LONGEST_REST = 8_000L
        private val ACTIONS = setOf("act", "settings")
        /** The only tools a learned task may have used. */
        private val LEARNED = ACTIONS + setOf("find", "screen")
        const val CUT = " (the user stopped this reply before its end)"
        const val BROKE = " (this reply broke off here, the user heard only this much)"
        const val DROPPED_EN = "The screen changed, so I dropped that request. Ask again."
        const val DROPPED_AR = "تغيّرت الشاشة، فتركت طلبك. اطلبه مرة ثانية."
    }
}
