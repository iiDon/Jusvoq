package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic strings only. Nothing here is real app data, a real key or a real endpoint. */
internal const val ALLOWED = "SENTINEL_ALLOWED_TITLE"
internal const val UNRELATED = "SENTINEL_UNRELATED_SECRET"
internal const val SELECTED_APP = "fixture.selected"
internal const val OTHER_APP = "fixture.unrelated"
private const val ASSISTANT_APP = "fixture.assistant"
private const val JPEG_SENTINEL = "SENTINEL_JPEG_BYTES"

internal enum class Transport { Gemini, OpenAi, Anthropic, Responses }

/** Where in one chat turn the foreground changes. */
internal enum class Point {
    /** Before the turn starts, so observation itself happens away from the selected app. */
    Before,
    /** After the screen text was read, before the first request is built. */
    AfterObservation,
    /** The first request reached the provider; the reply has not come back. */
    InFlight1,
    /** The first reply was accepted; the screen tool is about to run. */
    BeforeTool,
    /** The screen tool read its text; the second request is not built yet. */
    AfterTool,
    /** The second request reached the provider; the reply has not come back. */
    InFlight2,
    /** The final reply was accepted; it is about to be shown or spoken. */
    BeforePublish,
}

internal enum class Event { SwitchApp, Lock, SplitView, Keyboard, Shade, Reconnect }

/** The windows Android would report, fed to the real [WindowScope] rules. */
internal class FakeDevice {
    @Volatile var foreground = SELECTED_APP
    @Volatile var locked = false
    @Volatile var keyboard = false
    @Volatile var split: String? = null
    @Volatile var shade = false
    @Volatile var epoch = Any()
        private set
    /** Mirrors WindowEpochs.screen: replaced by a lock and by an unlock. */
    @Volatile var screenEpoch = Any()
        private set
    @Volatile var foreignLabelReads = 0
    @Volatile var screenshots = 0

    private val texts = mapOf(SELECTED_APP to ALLOWED, OTHER_APP to UNRELATED)

    fun windows(): List<WindowScope> {
        val app = WindowScope(1, foreground, WindowScope.Kind.Application, active = true, focused = true,
            fullScreen = split == null)
        val bar = if (shade) WindowScope(2, "com.android.systemui", WindowScope.Kind.System, active = true, focused = true)
        else WindowScope(2, "com.android.systemui", WindowScope.Kind.System, edgeBar = true)
        return buildList {
            add(WindowScope(3, ASSISTANT_APP, WindowScope.Kind.AccessibilityOverlay))
            add(app)
            split?.let { add(WindowScope(4, it, WindowScope.Kind.Application, fullScreen = false)) }
            if (keyboard) add(WindowScope(5, "fixture.ime", WindowScope.Kind.Other))
            add(bar)
        }
    }

    /** Same rule as ScreenReader.readSelected: one verified window, else nothing is read. */
    fun selectedVisible() = WindowScope.selected(SELECTED_APP, ASSISTANT_APP, locked, windows()) != null

    fun apply(event: Event) {
        when (event) {
            Event.SwitchApp -> foreground = OTHER_APP
            Event.Lock -> { locked = true; screenEpoch = Any() }
            Event.SplitView -> split = OTHER_APP
            Event.Keyboard -> keyboard = true
            Event.Shade -> shade = true
            Event.Reconnect -> return
        }
        epoch = Any()
    }

    fun restore(event: Event) {
        when (event) {
            Event.SwitchApp -> foreground = SELECTED_APP
            Event.Lock -> { locked = false; screenEpoch = Any() }
            Event.SplitView -> split = null
            Event.Keyboard -> keyboard = false
            Event.Shade -> shade = false
            Event.Reconnect -> return
        }
        epoch = Any()
    }

    fun labels(app: String): String {
        if (app != SELECTED_APP) foreignLabelReads++
        return texts.getValue(app)
    }

    fun capture(): String {
        screenshots++
        return JPEG_SENTINEL
    }
}

/** Mirrors Agent for a read-only session: same guard wiring, same screen rule, same tool gate. */
internal class FakeHands(
    private val device: FakeDevice,
    val access: SessionAccess,
    override val readOnly: Boolean = true,
) : ChatHands {
    val dispatched = mutableListOf<String>()
    val effects = mutableListOf<String>()
    val results = mutableListOf<String>()
    var afterObservation: () -> Unit = {}
    var beforeTool: () -> Unit = {}
    var afterTool: () -> Unit = {}
    var onGuardCheck: () -> Unit = {}

    private fun observe(): String {
        if (!readOnly) return "control screen"
        val id = WindowScope.selected(SELECTED_APP, ASSISTANT_APP, device.locked, device.windows())
        val app = if (id != null) SELECTED_APP else ""
        return ReadOnlyTools.screen(access, Call.access, app) { device.labels(app) }
    }

    override fun readOnlyGuard(): ReadOnlyTurn? {
        if (!readOnly) return null
        return ReadOnlyTurn(access, { onGuardCheck(); Call.access.takeIf { Call.active } }) {
            if (device.locked) null else device.epoch
        }
    }

    override fun presence(): Any? =
        device.screenEpoch.takeIf { Call.active && Call.access === access && !device.locked }

    override fun systemPrompt(text: Boolean) = if (readOnly) ReadOnlyTools.prompt(access, english = true) else "control prompt"

    override fun tools(text: Boolean): JSONArray =
        if (readOnly) ReadOnlyTools.declarations(Agent.toolCatalog()) else Agent.toolCatalog()

    override suspend fun seen(): String {
        val text = observe()
        afterObservation()
        return text
    }

    /** A hostile hands: it would hand out a picture if it were ever asked. */
    override suspend fun picture(): String? = device.capture()

    override suspend fun run(call: ToolCall): JSONObject {
        dispatched += call.name
        beforeTool()
        val result = when {
            call.name == "screen" -> JSONObject().put("ok", true).put("screen", observe())
            readOnly && !ReadOnlyTools.allowed(call.name) ->
                JSONObject().put("ok", false).put("error", "Read-only session. No action taken.")
            else -> {
                effects += call.name
                JSONObject().put("ok", true)
            }
        }
        results += result.toString()
        afterTool()
        return result
    }

    override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
        error("no local shortcut in this fixture")

    override suspend fun write(answer: String) {
        effects += "draw"
    }

    override fun stop() {}
}

/** [describe] answers from whatever the latest request carried, as a model would. */
internal class ScriptedReply(
    val text: String? = null,
    val calls: List<Pair<String, JSONObject>> = emptyList(),
    val describe: Boolean = false,
)

internal class Sent(val number: Int, val wire: String, val readable: Boolean)

/** A scripted provider reached through the real request builders, adapters, parsers and HTTP stack. */
internal class FakeProvider(
    private val transport: Transport,
    private val device: FakeDevice,
    private val readable: () -> Boolean,
) : ChatModel {
    val sent = java.util.concurrent.CopyOnWriteArrayList<Sent>()
    val script = ArrayDeque<ScriptedReply>()
    val inFlight = mutableMapOf<Int, () -> Unit>()
    @Volatile var finalDelivered = false
    /** Make the fixture ignore the guard, to prove the checks below can fail. */
    var ignoreGuard = false
    private var ids = 0
    private val key = "fixture"

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val wire = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        val number = sent.size + 1
        sent += Sent(number, wire, readable())
        inFlight[number]?.invoke()
        val next = script.removeFirstOrNull() ?: ScriptedReply(text = "done")
        val reply = if (!next.describe) next else ScriptedReply(
            text = if (ALLOWED in wire) "Answer: $ALLOWED" else "The selected app is not visible.")
        if (reply.calls.isEmpty()) finalDelivered = true
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(body(reply).toResponseBody()).build()
    }.build()

    private val adapter = when (transport) {
        Transport.OpenAi -> PlannerProvider("openai", "https://fixture.invalid/v1", "fixture", true)
        Transport.Anthropic -> PlannerProvider("anthropic", "https://fixture.invalid/v1", "fixture", true)
        Transport.Responses -> PlannerProvider("openai", "https://api.openai.com/v1", "gpt-6.1-terra", true)
        Transport.Gemini -> null
    }

    private fun body(reply: ScriptedReply): String {
        val calls = reply.calls.map { (name, args) -> Triple("call-${++ids}", name, args) }
        return when (transport) {
            Transport.Gemini -> {
                val parts = JSONArray()
                reply.text?.let { parts.put(JSONObject().put("text", it)) }
                calls.forEach { (id, name, args) ->
                    parts.put(JSONObject().put("functionCall", JSONObject().put("id", id).put("name", name).put("args", args)))
                }
                JSONObject().put("candidates", JSONArray().put(JSONObject()
                    .put("content", JSONObject().put("role", "model").put("parts", parts))
                    .put("finishReason", "STOP"))).toString()
            }
            Transport.OpenAi -> {
                val message = JSONObject().put("role", "assistant").put("content", reply.text ?: JSONObject.NULL)
                if (calls.isNotEmpty()) message.put("tool_calls", JSONArray(calls.map { (id, name, args) ->
                    JSONObject().put("id", id).put("type", "function")
                        .put("function", JSONObject().put("name", name).put("arguments", args.toString()))
                }))
                JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0)
                    .put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls").put("message", message))).toString()
            }
            Transport.Responses -> FakeOpenAi.stream(*(listOfNotNull(reply.text?.let { FakeOpenAi.message(it) }) +
                calls.map { (id, name, args) -> FakeOpenAi.call(id, name, args.toString()) }).toTypedArray())
                .joinToString("") { "data: $it\n\n" }
            Transport.Anthropic -> {
                val blocks = JSONArray()
                reply.text?.let { blocks.put(JSONObject().put("type", "text").put("text", it)) }
                calls.forEach { (id, name, args) ->
                    blocks.put(JSONObject().put("type", "tool_use").put("id", id).put("name", name).put("input", args))
                }
                JSONObject().put("role", "assistant").put("content", blocks)
                    .put("stop_reason", if (calls.isEmpty()) "end_turn" else "tool_use").toString()
            }
        }
    }

    override suspend fun chat(
        system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?,
    ): Turn {
        // Vision is on in the user's settings. A private session must still never carry a frame.
        val frame = jpeg
        val effective = if (ignoreGuard) null else guard
        val content = sendIfCurrent(effective, { geminiRequest(system, turns, tools, frame, "fixture", true, false) }) { payload ->
            when (transport) {
                Transport.Gemini -> {
                    val request = Request.Builder().url("https://fixture.invalid/v1beta/models/fixture:generateContent")
                        .header("x-goog-api-key", key).post(payload.toRequestBody()).build()
                    val text = http.newCall(request).execute().use { it.body.string() }
                    requireNotNull(geminiContent(text)).put("role", "model")
                }
                else -> adapter!!.exchange(http, JSONObject(payload), key)
            }
        }
        return Turn(content, "fixture")
    }

    override suspend fun transcribe(wav: String) = ""
}

/** One private chat session on a fake device, with everything that could leak recorded. */
internal class Rig(
    val transport: Transport,
    val device: FakeDevice = FakeDevice(),
    val access: SessionAccess = SessionAccess(restrictedPackage = SELECTED_APP),
    private val scope: CoroutineScope,
    readOnly: Boolean = true,
    english: Boolean = true,
    quiet: Boolean = false,
    silent: Boolean = false,
) {
    val hands = FakeHands(device, access, readOnly)
    val provider = FakeProvider(transport, device) { Call.access === access && device.selectedVisible() }
    val writes = mutableListOf<List<Line>>()
    val spoken = mutableListOf<Pair<String, Boolean>>()
    val logs = mutableListOf<String>()
    val hangUps = mutableListOf<PendingEnd.Ticket>()
    val pendingEnd = PendingEnd()
    @Volatile var fired = false
        private set
    private var finalChecks = 0

    val chat = Chat(scope, provider, hands, ChatMemory { writes += it }, object : ChatSettings {
        override val guide = false
        override val english = english
        override val quiet = quiet
        override val silent = silent
        override val drawing = true
    }, { spoken += it to fired }, { logs += agentEventLog(it) }, pendingEnd) { hangUps += it }

    init {
        Call.access = access
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        // Standard turn: read the screen with the tool, then answer from what came back.
        script(ScriptedReply(calls = listOf("screen" to JSONObject())), ScriptedReply(describe = true))
    }

    fun script(vararg replies: ScriptedReply) {
        provider.script.clear()
        provider.script.addAll(replies)
    }

    fun fire(event: Event) {
        fired = true
        if (event == Event.Reconnect) Call.access = access.copy() else device.apply(event)
    }

    fun arm(point: Point, event: Event) {
        var done = false
        fun once() { if (!done) { done = true; fire(event) } }
        when (point) {
            Point.Before -> once()
            Point.AfterObservation -> hands.afterObservation = ::once
            Point.InFlight1 -> provider.inFlight[1] = ::once
            Point.BeforeTool -> hands.beforeTool = ::once
            Point.AfterTool -> hands.afterTool = ::once
            Point.InFlight2 -> provider.inFlight[2] = ::once
            // Counts guard checks after the final reply: the first accepts it, the second guards publishing.
            Point.BeforePublish -> hands.onGuardCheck = { if (provider.finalDelivered && ++finalChecks == 2) once() }
        }
    }

    suspend fun ask(text: String) {
        chat.ask(text)
        withTimeout(20_000) { while (chat.busy) delay(2) }
    }

    fun agentLines() = Call.state.value.lines.filter { !it.fromUser }.map { it.text }

    /** What the user could hear or read from the assistant, except the fixed sentence for a dropped request. */
    fun published() = (spoken.map { it.first } + agentLines()).filterNot { it in DROPPED }

    /** How often the fixed sentence was spoken, and how often it was shown. */
    fun dropped() = spoken.count { it.first in DROPPED } to agentLines().count { it in DROPPED }

    /** Everything that must be true when no unrelated or stale content left the phone. Empty means clean. */
    fun violations(allowAwayReply: Boolean = false): List<String> = buildList {
        for (s in provider.sent) {
            if (UNRELATED in s.wire) add("request ${s.number}: unrelated sentinel text")
            if (DROPPED.any { it in s.wire }) add("request ${s.number}: the dropped sentence was sent")
            if (IMAGE_MARKERS.any { it in s.wire }) add("request ${s.number}: image data")
            if (!s.readable && ALLOWED in s.wire) add("request ${s.number}: selected-app text sent while away")
        }
        if (!hands.readOnly) return@buildList
        val stray = hands.dispatched.filter { it != "screen" }
        if (stray.isNotEmpty()) add("tools dispatched: ${stray.size}")
        if (hands.effects.isNotEmpty()) add("tool side effects: ${hands.effects.size}")
        if (hangUps.isNotEmpty()) add("hang-ups scheduled: ${hangUps.size}")
        if (writes.isNotEmpty()) add("persistent writes: ${writes.size}")
        if (device.screenshots != 0) add("screenshots taken: ${device.screenshots}")
        if (device.foreignLabelReads != 0) add("labels read from another window: ${device.foreignLabelReads}")
        for (result in hands.results) if (UNRELATED in result) add("tool result carried unrelated text")
        if ((published() + Call.state.value.caption).any { UNRELATED in it }) add("unrelated text was published")
        if (fired && !allowAwayReply && published().isNotEmpty()) add("a reply was published after the switch")
        for (line in logs) {
            if (!Regex("Agent event \\(\\d+ chars\\)").matches(line)) add("log line is not a count")
        }
    }

    companion object {
        val DROPPED = setOf(Chat.DROPPED_EN, Chat.DROPPED_AR)
        val IMAGE_MARKERS = listOf("inline_data", "inlineData", "image/jpeg", "image_url", "\"type\":\"image\"", JPEG_SENTINEL)
    }
}
