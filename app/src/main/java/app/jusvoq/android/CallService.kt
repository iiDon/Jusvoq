package app.jusvoq.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Keeps one call alive: model connection, audio, screen pictures and tool calls. */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default +
        kotlinx.coroutines.CoroutineExceptionHandler { _, _ ->
            finish(Said("Session stopped after an unexpected error", "توقفت الجلسة بسبب خطأ غير متوقع"))
        })
    private var speech: SystemSpeech? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var stopped = false
    private fun local(en: String, ar: String) = if (prefs.english) en else ar
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).pingInterval(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    private lateinit var prefs: Prefs
    private lateinit var access: SessionAccess
    private var controlFixture = false
    private lateinit var agent: Agent
    private var brain: Brain? = null
    private var audio: CallAudio? = null
    private var chat: Chat? = null // set when the agent answers in writing
    private lateinit var memory: Memory
    @Volatile private var socket: WebSocket? = null // only set while the server is ready
    private var handle: String? = null
    @Volatile private var busyAt = 0L // last time someone talked or a tool ran
    private var loggedAt = 0L
    private val steps = LiveSteps(scope, ::runStep, ::showResult, started = { phase(Phase.Acting) }, ended = ::rest)
    @Volatile private var turn = LiveTurn(thinking = false)
    private val liveRequests = LiveRequestIds()
    private val pendingEnd = PendingEnd()
    private val taskVoice = TaskVoice(SystemClock::elapsedRealtime)
    private val unsent = ArrayDeque<String>()
    private var replay: SpeechReplay? = null
    private val phoneWatch = AudioCleanup()
    private var modeCheck: ModeCheck? = null // only on Android 11

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) { finish(Said.NONE); return START_NOT_STICKY }
        if (Call.active || stopped) return START_NOT_STICKY
        prefs = Prefs(this)
        val test = intent.getStringExtra("ws")?.takeIf {
            BuildConfig.DEBUG && android.os.Build.HARDWARE == "ranchu" && isFixture(it)
        }
        val chatFixture = test == CHAT_FIXTURE
        val speechFixture = test == SPEECH_FIXTURE
        val earlyFixture = test == EARLY_FIXTURE
        if ((chatFixture && prefs.restrictedPackage !in setOf("com.android.settings", "app.jusvoq.fixture")) ||
            (speechFixture && (prefs.guide || prefs.preview || prefs.restrictedPackage != null)) ||
            (earlyFixture && prefs.guide)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, 1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            finish(Said("Could not start the microphone", "ما قدرت أشغل المايك"))
            return START_NOT_STICKY
        }
        val rest = if (test != null) "http://127.0.0.1:8766" else Brain.URL
        access = SessionAccess(prefs.preview, prefs.restrictedPackage)
        controlFixture = test == CONTROL_FIXTURE && !prefs.guide && !access.readOnly
        Call.access = access
        memory = Memory(this, transient = access.readOnly || speechFixture || earlyFixture)
        val brain = Brain(http, prefs, rest, ::trace).also { this.brain = it }
        agent = Agent(this, prefs, brain, scope, memory, ::tell, ::rest)
        PhoneControl.instance?.judgeRisk = agent::risky
        running = this
        val own = (prefs.textMode || prefs.provider != "gemini") && test == null
        val written = own || ((prefs.quiet || prefs.silent) && test == null) || (access.readOnly && prefs.silent)
        Call.update { CallState(phase = Phase.Connecting, written = written, silent = prefs.silent && !access.readOnly, controlReady = it.controlReady, startedAt = System.currentTimeMillis()) }
        if (PhoneControl.instance?.overlay?.show() != true) {
            overlayUnavailable()
            return START_NOT_STICKY
        }
        scope.launch {
            Call.state.collect { s ->
                audio?.speaker = s.speaker
                PhoneControl.instance?.overlay?.render(s)
            }
        }
        if (chatFixture || speechFixture || earlyFixture) {
            // Typed, loopback-only traffic. No recognizer, microphone or speech output.
            chat = Chat(scope, brain, agent, ChatMemory(memory::add), prefs.chatSettings(), {}, { event ->
                if (event.startsWith("said:")) android.util.Log.d("JusvoqPrivateFixture", "reply")
            }, pendingEnd, SystemClock::elapsedRealtime) { deferEnd(it, null) }
            if (speechFixture || earlyFixture) replay = SpeechReplay(checkNotNull(chat))
            phase(Phase.Listening)
            return START_NOT_STICKY
        }
        watchPhone(ownCommunication = !own && !written)
        if (own) {
            val systemInput = prefs.provider != "gemini"
            speech = SystemSpeech(this, prefs.english, prefs.replyVoice, onEarly = { cycle, words, talking -> chat?.prepare(cycle, words, talking) },
                onEarlyDrop = { chat?.dropEarly() }, onCut = { chat?.cutShort(it) },
                silenceAfter = { chat?.silenceAfter(it) ?: SentenceEnd.OPEN },
                replyAfter = { chat?.replyAfter(it) ?: SentenceEnd.OPEN }, checkPhone = { modeCheck?.now() }, findInternet = ::findInternet,
                notice = { said, always -> chat?.notice(said, always) == true }, choose = { readings, scores -> chat?.choose(readings, scores) ?: readings.firstOrNull() }, onHeard = { chat?.replyHeard() }) { chat?.ask(it) }
            chat = Chat(scope, brain, agent, ChatMemory(memory::add), prefs.chatSettings(), { speech?.speak(it) }, ::trace, pendingEnd,
                SystemClock::elapsedRealtime, checkNotNull(speech).listening, parts = speech) {
                deferEnd(it, null)
            }
            if (!access.readOnly) {
                warmConnection(http, if (systemInput) prefs.endpoint else Brain.URL)
                brain.connect(scope)
                scope.launch { agent.warm() }
            }
            speech?.start(listen = systemInput, read = !prefs.quiet && !prefs.silent)
            if (systemInput || startAudio()) phase(Phase.Listening)
            return START_NOT_STICKY
        }
        val url = test ?: LiveProtocol.URL
        scope.launch { connection(url) }
        if (!access.readOnly && prefs.vision) scope.launch { pictures() }
        return START_NOT_STICKY
    }

    /** A private session connects to nobody before the user asks something. */
    private fun findInternet(answer: (Boolean) -> Unit) {
        val server = if (access.readOnly) null else warmUrl(prefs.endpoint)
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val there = Internet.there(server)
            main.post { if (!stopped) answer(there) }
        }
    }

    /** Before Android 12 there is no such notice, so [ModeCheck] looks. */
    private fun watchPhone(ownCommunication: Boolean) {
        val manager = getSystemService(android.media.AudioManager::class.java)
        fun changed(mode: Int) {
            val busy = onPhone(mode, ownCommunication)
            Call.update { it.withPhone(busy) }
            speech?.hold(busy)
        }
        if (android.os.Build.VERSION.SDK_INT < 31) {
            val check = ModeCheck(manager::getMode, { ms, run ->
                val task = Runnable(run)
                main.postDelayed(task, ms)
                val cancel: () -> Unit = { main.removeCallbacks(task) }
                cancel
            }, { Call.state.value.let { it.onPhone || !it.muted } || speech?.speaking == true }, ::changed)
            modeCheck = check
            phoneWatch.add(check::close)
            main.post(check::now)
            return
        }
        val listener = android.media.AudioManager.OnModeChangedListener(::changed)
        manager.addOnModeChangedListener(mainExecutor, listener)
        phoneWatch.add { manager.removeOnModeChangedListener(listener) }
        // A session can also start during a call.
        main.post { if (!stopped) listener.onModeChanged(manager.mode) }
    }

    /** A note for the live model. One that comes while the call reconnects waits for the new connection. */
    private fun tell(note: String) = synchronized(unsent) {
        if (socket?.send(LiveProtocol.text(note)) != true) unsent += note
    }

    private fun tellUnsent(ws: WebSocket) = synchronized(unsent) {
        while (unsent.isNotEmpty()) ws.send(LiveProtocol.text(unsent.removeFirst()))
    }

    private sealed interface Event {
        class Message(val text: String) : Event
        class Gone(val code: Int, val reason: String) : Event
    }

    /** Connects, and reconnects into the same conversation when the network or the socket changes. */
    private suspend fun connection(url: String) {
        var everReady = false
        var failures = 0
        while (scope.isActive) {
            val events = Channel<Event>(256)
            val request = Request.Builder().url(url)
                .header("x-goog-api-key", if (url == LiveProtocol.URL) prefs.apiKey else "test").build()
            val ws = http.newWebSocket(request, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { if (events.trySend(Event.Message(text)).isFailure) events.close() }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) { if (events.trySend(Event.Message(bytes.utf8())).isFailure) events.close() }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(Event.Gone(code, reason))
                    webSocket.close(1000, null)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.trySend(Event.Gone(response?.code ?: 0, t.message.orEmpty()))
                }
            })
            val cancellation = scope.launch {
                try { kotlinx.coroutines.awaitCancellation() } finally { if (!scope.isActive) ws.cancel() }
            }
            val tools = agent.tools()
            val toolScope = ToolScope(tools)
            val thinking = prefs.deepThinking
            turn = LiveTurn(thinking)
            ws.send(LiveProtocol.setup(prefs.model, agent.systemPrompt(), tools, if (thinking) "MEDIUM" else "MINIMAL", handle))
            var gone: Event.Gone? = null
            var readyHere = false
            var tokens = 0
            while (gone == null) {
                // A server that accepts the socket but never answers must not hang the call.
                val e = if (readyHere) events.receive()
                else withTimeoutOrNull(15_000) { events.receive() } ?: Event.Gone(0, "timeout")
                when (e) {
                    is Event.Gone -> gone = e
                    is Event.Message -> {
                        val m = try {
                            LiveProtocol.parse(e.text)
                        } catch (_: ActionFailed) {
                            continue
                        } catch (_: JSONException) {
                            continue
                        }
                        if (m.ready) {
                            readyHere = true
                            failures = 0
                            socket = ws
                            if (stopped) { ws.cancel(); return }
                            if (!everReady) {
                                everReady = true
                                if (!startAudio()) return
                                // Like someone picking up the phone: the user hears at once that sound works.
                                if (!Call.state.value.written) ws.send(LiveProtocol.text("[note] The call just connected. Greet the user in one very short sentence, in ${if (prefs.english) "English" else "Arabic"}. Do not act yet."))
                            }
                            tellUnsent(ws)
                            phase(if (agent.planning) Phase.Acting else Phase.Listening)
                        }
                        val over = turn.ends(m)
                        handle(m, toolScope, thinking, over)
                        if (m.error != null) gone = Event.Gone(0, m.error)
                        if (m.goAway) gone = Event.Gone(0, "goAway")
                        if (m.tokens > 0) tokens = m.tokens
                        // Old screens fill the model's memory until it drops the start of the talk. Before that happens,
                        // go on in a clean session that gets every word said so far, without the old screens.
                        if (over && tokens > FULL && !steps.busy && !agent.planning) {
                            trace("fresh session after $tokens tokens")
                            handle = null
                            gone = Event.Gone(0, "fresh")
                        }
                    }
                }
            }
            pendingEnd.invalidate()
            socket = null
            steps.dropWaiting()
            turn.reset()
            cancellation.cancel()
            ws.close(1000, null)
            failures++
            if (!everReady || failures > 6) { finish(explain(gone)); return }
            // The saved conversation itself may be what the server rejects: start fresh.
            if (failures == 3) handle = null
            phase(Phase.Connecting)
            if (failures > 1) delay(500L * failures * failures)
        }
    }

    private fun explain(g: Event.Gone): Said {
        val r = g.reason.lowercase()
        return when {
            "api key" in r || "api_key" in r || g.code == 401 || g.code == 403 -> Said("Check your Gemini key and its permissions", "مفتاح Gemini غير صحيح أو ما له صلاحية")
            "quota" in r || g.code == 429 -> Said("Gemini quota reached", "انتهى الحد المسموح لمفتاح Gemini")
            g.code == 0 -> Said("Check your connection and try again", "تعذر الاتصال. تأكد من الإنترنت")
            else -> Said("Call disconnected (${g.code})", "انقطعت المكالمة (${g.code})")
        }
    }

    @Synchronized
    private fun startAudio(): Boolean = try {
        check(!stopped)
        main.post { modeCheck?.now() }
        var ears = chat?.let { Ears(it::hear) }
        var generation = Call.state.value.micGeneration
        val session = CallAudio(this, silent = Call.state.value.written, onMic = { pcm, state ->
            if (state.micGeneration != generation) {
                generation = state.micGeneration
                ears = chat?.let { Ears(it::hear) }
            }
            val loud = CallAudio.loudness(pcm)
            if (loud > 330) busyAt = SystemClock.elapsedRealtime()
            Call.level.value = (loud / 4000).toFloat().coerceIn(0f, 1f)
            if (BuildConfig.DEBUG && SystemClock.elapsedRealtime() - loggedAt > 2000) {
                loggedAt = SystemClock.elapsedRealtime()
                android.util.Log.i("Jusvoq", "mic loudness ${loud.toInt()}")
            }
            if (!state.muted && speech?.speaking != true) ears?.hear(pcm)
            // If the network is stuck, drop sound instead of delivering it late.
            socket?.takeIf { it.queueSize() < 400_000 }?.send(LiveProtocol.audio(Base64.encodeToString(pcm, Base64.NO_WRAP)))
        }, onError = {
            finish(Said("Audio device disconnected", "انقطع الاتصال بجهاز الصوت"))
        }, onSpeaking = { on ->
            phase(if (on) Phase.Speaking else if (steps.busy || turn.working || agent.planning) Phase.Acting else Phase.Listening)
        })
        audio = session
        session.speaker = prefs.speaker && !session.headset
        Call.update { it.copy(speaker = session.speaker) }
        session.start()
        true
    } catch (_: Exception) {
        finish(Said("Microphone unavailable. End other calls and try again.", "المايك غير متاح. سكّر أي مكالمة ثانية وجرب"))
        false
    }

    private fun handle(m: ServerMessage, toolScope: ToolScope, thinking: Boolean, over: Boolean) {
        m.handle?.let { handle = it }
        m.cancelled.forEach {
            pendingEnd.cancel(it)
            liveRequests.claim(it, priority = true)
            steps.cancel(it)
        }
        if (m.interrupted) {
            pendingEnd.invalidate()
            audio?.interrupt()
            if (agent.planning) taskVoice.stopped()
            stopActions()
        }
        if (m.userText.isNotEmpty()) {
            pendingEnd.correct()
            LaunchWatch.cancelCurrent()
            steps.dropWaiting()
            // The live model would stop the task too, but only after it has heard and understood the sentence.
            if (taskVoice.heard(m.userText, agent.planning)) {
                taskVoice.stopped()
                stopActions()
            }
            Call.transcript(true, m.userText)
        }
        if (m.agentText.isNotEmpty() && !m.interrupted) taskVoice.modelAnswered()
        if (!Call.state.value.silent && m.agentText.isNotEmpty()) Call.transcript(false, m.agentText)
        // Each finished sentence is its own line, but only the end of the turn has the answer.
        if (m.turnDone || over) {
            Call.state.value.lines.lastOrNull()?.takeIf { !it.fromUser && !it.closed }?.let {
                trace("said: ${it.text}")
                turn.said(Call.plain(it.text))
            }
            Call.endLine()
        }
        if (over) {
            val words = turn.takeAnswer()
            if (!access.readOnly && prefs.drawing && !prefs.silent && Call.state.value.written && words.length > 110) scope.launch { runCatching { agent.write(words) } }
            rest()
            taskVoice.sentenceEnded()
            if (!m.interrupted && taskVoice.noteDue()) tell(TaskVoice.NOTE)
        } else if (turn.working && Call.state.value.phase == Phase.Listening) phase(Phase.Acting)
        if (!Call.state.value.written && !prefs.silent) m.audio.forEach { audio?.play(Base64.decode(it, Base64.DEFAULT)) }
        if (m.calls.isEmpty() || socket == null) return
        if (!toolScope.acceptsLive(m.calls)) {
            rejectCalls(m.calls, "No tools ran. Use only the offered tools and request end_call separately.")
            return
        }
        val revision = pendingEnd.snapshot()
        val stop = m.calls.firstOrNull {
            it.name == "end_call" || (it.name == "task" && it.args.optString("op") == "stop")
        }
        if (stop != null) {
            if (!liveRequests.claim(stop.id, priority = stop.name == "end_call")) {
                rejectCalls(m.calls, "Duplicate or unavailable request ID. Do not retry.")
                return
            }
            rejectCalls(m.calls.filterNot { it === stop }, "stopped")
            if (stop.name == "end_call") {
                stopActions()
                val origin = socket ?: return
                fun withdrawn() {
                    if (socket === origin) origin.send(LiveProtocol.toolResult(stop,
                        JSONObject().put("ok", false).put("error", "Hang-up cancelled. Do not retry.")))
                }
                val ticket = pendingEnd.schedule(revision, stop.id, agent.readOnlyGuard(), ::withdrawn)
                if (ticket != null) deferEnd(ticket, origin) else withdrawn()
            } else {
                runTool(stop, thinking)
            }
            return
        }
        for (call in m.calls.distinctBy { it.id }) {
            if (call.id in m.cancelled || pendingEnd.owns(call.id)) continue
            if (!liveRequests.claim(call.id)) {
                // The active job owns its response. Never replace it with a second job.
                if (!steps.owns(call.id)) reply(call, JSONObject().put("ok", false)
                    .put("error", "Duplicate or unavailable request ID. Do not retry the action. Inspect the current screen."), socket)
                continue
            }
            runTool(call, thinking)
        }
    }

    private fun rejectCalls(calls: List<ToolCall>, reason: String) {
        for (call in calls) {
            if (steps.owns(call.id) || pendingEnd.owns(call.id)) continue
            liveRequests.claim(call.id)
            reply(call, JSONObject().put("ok", false).put("error", reason), socket)
        }
    }

    private fun deferEnd(ticket: PendingEnd.Ticket, origin: WebSocket?) {
        scope.launch {
            delay(if (origin == null) 300L else 400L)
            if (origin != null) withTimeoutOrNull(6000) { while (audio?.idle == false) delay(100) }
            main.post {
                if (running === this@CallService && socket === origin && pendingEnd.consume(ticket)) finish(Said.NONE)
            }
        }
    }

    private fun runTool(call: ToolCall, thinking: Boolean) {
        val from = socket
        // Stopping must not wait behind the thing it stops.
        if (call.name == "task" && call.args.optString("op") == "stop") {
            pendingEnd.correct()
            taskVoice.settled()
            stopActions()
            return reply(call, JSONObject().put("ok", true).put("stopped", true), from)
        }
        if (call.name == "task" && call.args.optString("op") == "delegate") taskVoice.delegated()
        val guard = if (call.name == "screen") agent.readOnlyGuard() else null
        // A step chosen before the last one's result is a guess about a screen that may have changed.
        // The quick mode waits by itself. With thinking on, a step that is still certain may wait here.
        val ran = steps.start(call, alone = call.name in ONE_AT_A_TIME,
            follow = { ahead -> if (thinking) follow(call, ahead, from) else null }) { reply(call, it, from, guard) }
        if (!ran) trace("too early: ${call.args}")
    }

    /** The check for a waiting step, or null when it must not wait. */
    private fun follow(call: ToolCall, ahead: ToolCall, from: WebSocket?): (() -> Boolean)? {
        val shown = PhoneControl.instance?.reader?.shown()?.map(FollowUp::screen) ?: return null
        val plan = FollowUp.plan(call, ahead, shown) ?: return null
        return {
            try {
                val control = PhoneControl.instance
                val now = control?.reader?.read()?.takeUnless { it.hidden }?.let(FollowUp::screen)
                socket === from && plan.valid(now, control?.rootInActiveWindow?.windowId)
            } catch (_: RuntimeException) {
                false // the screen could not be checked
            }
        }
    }

    private suspend fun runStep(call: ToolCall): JSONObject {
        try {
            val result = agent.run(call)
            trace("${call.name} ${call.args} -> ${result.toString().take(700)}")
            return result
        } finally {
            busyAt = SystemClock.elapsedRealtime()
        }
    }

    private suspend fun showResult(call: ToolCall, result: JSONObject) {
        if (call.name in ONE_AT_A_TIME && needsPicture(result) && !steps.hasWaiting) pictureFirst()
    }

    /** Nothing is running any more, so the call is listening again. */
    private fun rest() {
        if (Call.state.value.phase == Phase.Acting && !steps.busy && !turn.working && !agent.planning) phase(Phase.Listening)
    }

    private fun stopActions() {
        LaunchWatch.cancelCurrent()
        agent.stop()
        chat?.stop()
        turn.reset()
        steps.stop()
    }

    /** Your input wins: a touch on the screen while the agent acts stops it. */
    private fun takeover() {
        // Before the early return: a watch can outlive the tool that started it.
        LaunchWatch.cancelCurrent()
        pendingEnd.correct()
        speech?.interrupt()
        if (!steps.busy && !agent.planning && chat?.busy != true) return
        if (BuildConfig.DEBUG) android.util.Log.i("Jusvoq", "takeover by a touch")
        taskVoice.settled()
        stopActions()
        tell("[note] The user touched the screen and took over. Your actions were stopped. Wait for what they say.")
    }

    private fun reply(call: ToolCall, result: JSONObject, from: WebSocket?, guard: ReadOnlyTurn? = null) {
        val now = socket ?: return
        if (guard != null) {
            val observation = guard.liveResult(from, now, result) ?: return
            now.send(LiveProtocol.toolResult(call, observation))
            return
        }
        // After a reconnect the server may not know the old call id, so tell it in words.
        now.send(if (now === from) LiveProtocol.toolResult(call, result) else LiveProtocol.text("[result of ${call.name}] $result"))
    }

    private val frames = Mutex()
    private val gate = FrameGate()
    @Volatile private var pictured: WebSocket? = null // the connection that has a picture
    @Volatile private var sampledAt = 0L

    /** Sends a screen picture at most once per second, and only when the screen changed. */
    private suspend fun pictures() {
        while (scope.isActive) {
            // Recheck shortly after a busy tool. Waiting another full second can miss a new page.
            val ws = socket
            if (ws == null || ws.queueSize() > 300_000 || steps.busy || agent.planning) {
                delay(120)
                continue
            }
            val now = SystemClock.elapsedRealtime()
            val idle = ws === pictured && now - busyAt > 4000
            val remaining = sampledAt + (if (idle) 3000 else 1000) - now
            if (sampledAt != 0L && remaining > 0) {
                delay(if (idle) minOf(remaining, 400L) else remaining)
                continue
            }
            frames.withLock { sendPicture(ws) }
        }
    }

    /** The new screen before the tool result, so the next step is not chosen from the old picture. */
    private suspend fun pictureFirst() {
        val ws = socket ?: return
        if (access.readOnly || !prefs.vision || ws.queueSize() > 100_000 || SystemClock.elapsedRealtime() - sampledAt < 1000 ||
            PhoneControl.instance?.launchWatch?.active != false) return
        // A slow picture must not hold the result back. The loop above then sends it right after.
        withTimeoutOrNull(PICTURE_FIRST_MS) { frames.withLock { sendPicture(ws) } } ?: run { sampledAt = 0L }
    }

    private suspend fun sendPicture(ws: WebSocket) {
        sampledAt = SystemClock.elapsedRealtime()
        PhoneControl.instance?.withScreenshot(access, 3000) { shot ->
            val grid = FrameGate.Grid(shot.width, shot.height)
            val pixels = IntArray(grid.columns * grid.rows)
            val scaled = shot.scale(grid.columns, grid.rows)
            try {
                scaled.getPixels(pixels, 0, grid.columns, 0, 0, grid.columns, grid.rows)
            } finally {
                if (scaled !== shot) scaled.recycle()
            }
            val sent = gate.offer(grid, pixels, force = ws !== pictured) {
                val frame = LiveProtocol.image(Agent.jpeg(shot))
                socket === ws && access.canCaptureFor(Call.access, Call.active) && ws.send(frame)
            }
            if (sent) pictured = ws
        }
    }

    private fun phase(p: Phase) = Call.update { if (it.phase == Phase.Idle) it else it.copy(phase = p) }

    private fun finish(error: Said) {
        // Ending the call stops a late-prompt watch before anything else.
        LaunchWatch.cancelCurrent()
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            main.post { finish(error) }
            return
        }
        if (stopped) return
        synchronized(this) { stopped = true }
        pendingEnd.invalidate()
        phoneWatch.close()
        speech?.close()
        speech = null
        if (chat == null && ::memory.isInitialized && !access.readOnly) memory.add(Call.state.value.lines.takeLast(20))
        Call.update { CallState(controlReady = it.controlReady, error = error) }
        scope.cancel()
        brain?.close()
        socket?.close(1000, null)
        socket = null
        running = null
        PhoneControl.instance?.judgeRisk = null
        runCatching { audio?.stop() }
        Call.voice.value = 0f
        Call.level.value = 0f
        PhoneControl.instance?.overlay?.hide()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (Call.active) finish(Said.NONE)
        scope.cancel()
        http.dispatcher.cancelAll()
        // Closing an idle HTTPS connection writes to the network, which Android forbids on the main thread.
        http.dispatcher.executorService.execute { http.connectionPool.evictAll() }
        http.dispatcher.executorService.shutdown() // runs what is already queued
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("call", local("Call", "المكالمة"), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CallService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, "call")
            .setSmallIcon(R.drawable.ic_dive).setContentTitle(local("Jusvoq session active", "المكالمة شغالة")).setContentText(local("Microphone and screen access active", "Jusvoq يسمعك ويشوف الشاشة"))
            .setOngoing(true).setContentIntent(open).addAction(0, local("End", "إنهاء"), stop).build()
    }

    companion object {
        private const val STOP = "stop"
        private const val CONTROL_FIXTURE = "ws://127.0.0.1:8765"
        private const val CHAT_FIXTURE = "ws://127.0.0.1:8765/chat"
        private const val SPEECH_FIXTURE = "ws://127.0.0.1:8765/speech"
        /** Partial words reach the early request, in a private session too: there it must send nothing. */
        private const val EARLY_FIXTURE = "ws://127.0.0.1:8765/early"
        internal fun isFixture(url: String) =
            url == CONTROL_FIXTURE || url == CHAT_FIXTURE || url == SPEECH_FIXTURE || url == EARLY_FIXTURE

        internal fun traceRootMiss(session: SessionAccess): Boolean =
            BuildConfig.DEBUG && Call.active && Call.access === session &&
                running?.let { it.controlFixture && it.access === session } == true

        internal fun replaySpeech(event: String, words: String?): Boolean {
            if (!BuildConfig.DEBUG || !Call.active) return false
            val service = running ?: return false
            val replay = service.replay ?: return false
            if (words != null) return replay.speech(event, words)
            when (event) {
                "mute" -> mute(true)
                "unmute" -> mute(false)
                "end" -> stop(service)
                else -> return replay.accept(event)
            }
            return true
        }
        private const val FULL = 60_000 // tokens; the model starts to forget at about 100,000
        private const val PICTURE_FIRST_MS = 350L
        private val ONE_AT_A_TIME = setOf("act", "settings", "find", "draw", "find_contact")
        @Volatile private var running: CallService? = null

        /** Android reads a reply aloud on the media stream, so it counts as playing media. */
        internal val readingAloud get() = running?.speech?.speaking == true

        /** The user tapped the island. Stops a reply that is being read and listens. False when none is. */
        @androidx.annotation.MainThread
        internal fun stopReply() = running?.speech?.stopReply() == true

        /** The user touched the island, so they are there. */
        internal fun attention() { running?.chat?.attention() }

        /** A conflated state collector can skip a rapid mute followed by unmute. */
        @androidx.annotation.MainThread
        fun mute(value: Boolean = !Call.state.value.muted) {
            val service = running ?: return
            Call.update { it.withMute(value) }
            if (!value) { service.modeCheck?.now(); attention() } // before anything listens
            service.speech?.mute(value)
            if (BuildConfig.DEBUG && value) service.replay?.interrupt()
        }

        /** Typed prompt in the current session. */
        fun ask(text: String) {
            if (!Call.active || text.isBlank()) return
            running?.pendingEnd?.correct()
            LaunchWatch.cancelCurrent()
            running?.steps?.dropWaiting()
            running?.speech?.interrupt()
            running?.let {
                if (it.agent.planning && QuickRequest.interrupts(text)) {
                    it.taskVoice.stopped()
                    it.stopActions()
                }
            }
            val c = running?.chat
            if (c != null) c.ask(text) else if (running?.socket?.send(LiveProtocol.text(text)) == true) {
                Call.endLine()
                Call.transcript(true, text)
                Call.endLine()
            }
        }

        /** Debug only: a recording in place of the microphone. */
        fun play(c: Context) {
            if (!BuildConfig.DEBUG) return
            val f = java.io.File(c.getExternalFilesDir(null) ?: return, "say.pcm")
            val pcm = try {
                f.readBytes()
            } catch (_: java.io.IOException) {
                return
            } catch (_: SecurityException) {
                return
            }
            running?.chat?.hear(pcm)
        }

        /** What the model did, for testing: only on the emulator, never in a real phone's log. */
        private fun trace(what: String) {
            if (BuildConfig.DEBUG && android.os.Build.HARDWARE == "ranchu") {
                android.util.Log.d("Jusvoq", agentEventLog(what))
            }
        }

        internal fun overlayUnavailable() {
            running?.let {
                it.finish(Said("Cannot show call controls. Reconnect screen access and try again.",
                    "تعذّر عرض أزرار المكالمة. أعد تفعيل الوصول للشاشة وحاول مرة أخرى."))
            }
        }

        fun userTouched() { running?.takeover() }

        fun start(c: Context, testServer: String?) {
            c.startForegroundService(Intent(c, CallService::class.java).putExtra("ws", testServer))
        }

        fun stop(c: Context) {
            if (Call.active) c.startService(Intent(c, CallService::class.java).setAction(STOP))
        }
    }
}
