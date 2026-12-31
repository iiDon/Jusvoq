package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One open connection to the Responses API for a chat on the user's ChatGPT plan. A step sends only what is new.
 * developers.openai.com/api/docs/guides/websocket-mode: `response.create` with `previous_response_id` and new items, one
 * response at a time in a lane, up to 60 minutes, and with `store: false` only this connection knows its past responses.
 *
 * The plan's pages describe continuing over a WebSocket but do not promise that the route is open to an app
 * (developers.openai.com/siwc/token-sharing-open-source/preview-limitations). So this only ever saves time: [ask] answers
 * null whenever the connection cannot be used, and the caller sends the same request over HTTP. Nobody waits for it to open.
 *
 * There is no warm-up with `generate: false`: the documentation does not say whether it counts toward the plan's limits.
 */
internal class PlanSocket(
    http: OkHttpClient, private val tokens: PlanTokens, private val scope: CoroutineScope,
    private val route: SocketRoute = SocketRoute.shared,
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** Until the first sign of life after a request. HTTP is asked instead after that. */
    private val firstEvent: Long = 8_000,
    /** Between two events, as over HTTP. */
    private val silence: Long = 40_000,
) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    /** One request at a time. A second one goes over HTTP instead of waiting. */
    private val lane = Mutex()
    private var link: Link? = null
    private var closed = false
    /** The last request was refused here in a way that HTTP may not share. */
    @Volatile private var doubted = false

    private inner class Link(val token: String) : WebSocketListener() {
        val events = Channel<String>(Channel.UNLIMITED)
        lateinit var socket: WebSocket
        /** Negative until it is open. */
        @Volatile var openedAt = -1L
        @Volatile var gone = false
        /** Only the holder of [lane] uses it. */
        var chain: SocketChain? = null

        override fun onOpen(webSocket: WebSocket, response: Response) { openedAt = clock() }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length <= MAX_EVENT) events.trySend(text) else { end(); webSocket.cancel() }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            end()
            webSocket.close(NORMAL, null)
        }

        // The exception's text can hold an address, so only the status is used.
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val ours = gone
            end()
            if (!ours && openedAt < 0) route.notOpened(response?.code, clock())
        }

        /** Events that already arrived can still be read. */
        fun end() {
            gone = true
            events.close()
        }
    }

    /** The next request can use the connection. */
    val isOpen: Boolean @Synchronized get() = link?.let { it.openedAt >= 0 && !it.gone } == true

    /** Opens the connection in the background, so that the first request may find it ready. */
    fun open() {
        synchronized(all) { all += this }
        scope.launch {
            // A sign-in that ended is told by the request itself.
            val token = try { tokens.access() } catch (_: PlanFailed) { return@launch }
            ready(token)
        }
    }

    /** For the end of the call. */
    fun close() {
        synchronized(all) { all -= this }
        synchronized(this) {
            closed = true
            // As over HTTP, a response that is still being written ends with its connection.
            link?.let { if (lane.isLocked) it.socket.cancel() else it.socket.close(NORMAL, null); it.end() }
            link = null
        }
    }

    /** The sign-in ended or changed. The next request with a valid token opens a new connection. */
    @Synchronized
    fun drop() {
        link?.let { it.end(); it.socket.cancel() }
        link = null
    }

    /** The open connection for [token], or null. When there is none, one starts to open for the next request. */
    @Synchronized
    private fun ready(token: String): Link? {
        val usable = !closed && route.usable(clock())
        link?.let {
            // A connection belongs to the token it was opened with, so a renewed token or another account gets its own.
            val old = it.token != token || it.openedAt >= 0 && clock() - it.openedAt >= MAX_AGE
            if (usable && !it.gone && !old) return if (it.openedAt >= 0) it else null
            it.end()
            it.socket.close(NORMAL, null)
            link = null
        }
        if (!usable) return null
        val next = Link(token)
        next.socket = http.newWebSocket(Request.Builder().url(OpenAiAuth.RESPONSES).header("Authorization", "Bearer $token").build(), next)
        link = next
        return null
    }

    /**
     * The API has no event that cancels a response, and the next one in the lane would wait behind it
     * (developers.openai.com/api/reference/resources/responses/websocket-events). So a response nobody wants ends with its connection.
     */
    @Synchronized
    private fun replace(old: Link) {
        old.end()
        old.socket.cancel()
        // Someone else already ended it: after a sign-out nothing may open again with this token.
        if (link !== old) return
        link = null
        ready(old.token)
    }

    /**
     * Sends [body] here and reads its answer. Null means that nothing of an answer had arrived, so the same request may go
     * over HTTP. Once output has begun a failure is final, as over HTTP: its text may already have been used.
     */
    suspend fun ask(
        token: String, body: JSONObject, tools: Boolean, search: Boolean, onText: (String) -> Unit, onUsage: (TokenUsage) -> Unit,
    ): JSONObject? {
        doubted = false
        if (!lane.tryLock()) return null
        try {
            val now = ready(token) ?: return null
            return withContext(Dispatchers.IO) { exchange(now, body, tools, search, onText, onUsage) }
        } finally {
            lane.unlock()
        }
    }

    /** The request that failed here worked unchanged over HTTP, so the refusal was about this connection. */
    fun workedOverHttp() {
        if (doubted) route.doubted()
        doubted = false
    }

    private suspend fun exchange(
        link: Link, body: JSONObject, tools: Boolean, search: Boolean, onText: (String) -> Unit, onUsage: (TokenUsage) -> Unit,
    ): JSONObject? {
        val context = kotlinx.coroutines.currentCoroutineContext()
        val before = link.chain
        val from = before?.follows(body)
        link.chain = null
        val sent = event(body, before?.id, from)
        val reader = ResponsesReader(tools, search, context[LiveReply]) { context.ensureActive(); onText(it) }
        val until = clock() + LONGEST
        var begun = false
        var over = false
        var status = 0
        try {
            // What came while nothing was asked is not an answer. An error there says that the connection is ending.
            while (true) {
                val stray = link.events.tryReceive().getOrNull() ?: break
                if (modelObject(stray).optString("type") == "error") throw interrupted()
            }
            context[ModelClock]?.sent(socket = true)
            if (!link.socket.send(sent.toString())) throw interrupted()
            var wait = firstEvent
            while (true) {
                val text = withTimeoutOrNull(minOf(wait, until - clock())) { link.events.receiveCatching().getOrNull() } ?: throw interrupted()
                context.ensureActive()
                wait = silence
                val event = modelObject(text)
                val type = event.optString("type")
                if (type in ENDS) over = true
                if (type.startsWith("response.") && type !in NO_OUTPUT) begun = true
                if (type == "error") status = event.optInt("status")
                context[ModelClock]?.event(type)
                if (!reader.accept(event)) continue
                reader.usage?.let(onUsage)
                val reply = reader.result()
                val id = event.optJSONObject("response")?.opt("id") as? String
                if (!id.isNullOrBlank()) link.chain = SocketChain.after(before.takeIf { from != null }, id, body, reply)
                route.worked()
                return reply
            }
        } catch (_: JSONException) {
            context.ensureActive()
            if (begun) throw ActionFailed("Invalid model response")
            route.missed(clock())
            return null
        } catch (e: ActionFailed) {
            context.ensureActive()
            if (begun) throw e
            val code = (e as? ResponsesError)?.code
            when {
                code == "websocket_connection_limit_reached" -> over = false
                code == "subscription_sharing_route_not_supported" -> { route.refused(); over = false }
                SocketRoute.refusal(status) -> doubted = true
                else -> route.missed(clock())
            }
            return null
        } finally {
            if (!over) replace(link)
        }
    }

    private fun interrupted() = ActionFailed("Provider connection interrupted")

    companion object {
        /** Before OpenAI's own limit of 60 minutes, so a request does not meet it. */
        const val MAX_AGE = 55 * 60_000L
        private const val LONGEST = 120_000L
        private const val MAX_EVENT = 2_000_000
        private const val NORMAL = 1000
        private val ENDS = setOf("response.completed", "response.failed", "response.incomplete", "response.cancelled", "error")
        private val NO_OUTPUT = setOf("response.created", "response.queued", "response.in_progress", "response.failed",
            "response.incomplete", "response.cancelled")
        private val all = HashSet<PlanSocket>()

        fun signedOut() = synchronized(all) { all.toList() }.forEach(PlanSocket::drop)

        /**
         * The same fields as over HTTP except `stream`, which this mode does not use. Tools and settings are repeated,
         * as the guide's examples do. From item [from] on when it continues [previous], otherwise everything.
         */
        fun event(body: JSONObject, previous: String?, from: Int?): JSONObject {
            val event = JSONObject().put("type", "response.create")
            for (key in body.keys()) if (key != "stream" && key != "input") event.put(key, body.get(key))
            val input = body.getJSONArray("input")
            if (from == null) return event.put("input", input)
            return event.put("previous_response_id", previous)
                .put("input", JSONArray().apply { for (i in from until input.length()) put(input.get(i)) })
        }
    }
}

/** What this app run learned about the route. Shared by all calls. */
internal class SocketRoute {
    private var off = false
    private var doubts = 0
    private var misses = 0
    private var restUntil = Long.MIN_VALUE

    @Synchronized fun usable(now: Long) = !off && now >= restUntil

    /** Not open to this app. It stays that way until the app closes. */
    @Synchronized fun refused() { off = true }

    /** HTTP took what this route refused. Not forgotten after a success, or every second step could pay for it. */
    @Synchronized fun doubted() { if (++doubts >= 2) off = true }

    /** The user waited for nothing. Twice in a row is enough for a while. */
    @Synchronized fun missed(now: Long) { if (++misses >= 2) { misses = 0; restUntil = now + LONG_REST } }

    @Synchronized fun worked() { misses = 0 }

    /** [status] is what the server said instead of opening it, null when it said nothing. */
    @Synchronized fun notOpened(status: Int?, now: Long) {
        if (status != null && (status < 400 || refusal(status))) off = true else restUntil = now + SHORT_REST
    }

    companion object {
        val shared = SocketRoute()
        private const val SHORT_REST = 30_000L
        private const val LONG_REST = 10 * 60_000L

        /** A sign-in to renew, a timeout, a limit and a server error can pass. Any other refusal is about the request. */
        fun refusal(status: Int) = status in 400..499 && status !in setOf(401, 408, 429)
    }
}

/** What the server holds after one response of a connection: its input and its output. */
internal class SocketChain private constructor(
    val id: String, private val settings: JSONObject, private val items: List<JSONObject>, private val pictures: Int,
) {
    /**
     * The index of the first new item when [next] is this conversation plus something at its end, otherwise null.
     * Model, tools, effort and rules must be the same. Two differences do not count: a cache breakpoint that moved on, and a
     * picture that [next] no longer repeats. The server still has that picture, so only [STALE_PICTURES] may collect.
     */
    fun follows(next: JSONObject): Int? {
        if (pictures > STALE_PICTURES) return null
        val keys = next.keys().asSequence().filter { it != "input" }.toList()
        if (keys.size != settings.length() || keys.any { !settings.has(it) || !same(settings.get(it), next.get(it)) }) return null
        val input = next.getJSONArray("input")
        if (input.length() <= items.size) return null
        for (i in items.indices) {
            val item = input.getJSONObject(i)
            if (pictures(item) > 0 || !same(items[i], plain(item))) return null
        }
        return items.size
    }

    companion object {
        /**
         * An old picture costs about 1,400 tokens and can mislead. Sending the text again costs more than two of them, and
         * less than a long row of them.
         */
        const val STALE_PICTURES = 2

        /** [before] is the chain that [body] continued, or null when it was sent in full. */
        fun after(before: SocketChain?, id: String, body: JSONObject, reply: JSONObject): SocketChain {
            val input = body.getJSONArray("input")
            val sent = (0 until input.length()).map(input::getJSONObject)
            return SocketChain(id, copy(body, "input"), sent.map(::plain) + ResponsesApi.replayed(reply), (before?.pictures ?: 0) + sent.sumOf(::pictures))
        }

        private fun parts(item: JSONObject): List<JSONObject> =
            item.optJSONArray("content")?.let { c -> (0 until c.length()).mapNotNull(c::optJSONObject) }.orEmpty()

        private fun picture(part: JSONObject) = part.optString("type") == "input_image"
        private fun pictures(item: JSONObject) = parts(item).count(::picture)

        /** Without pictures and breakpoints. */
        private fun plain(item: JSONObject): JSONObject {
            val parts = parts(item)
            if (parts.none { picture(it) || it.has(MARK) }) return item
            val content = JSONArray()
            for (part in parts) if (!picture(part)) content.put(copy(part, MARK))
            return copy(item, "content").put("content", content)
        }

        private fun copy(from: JSONObject, without: String) = JSONObject().apply {
            for (key in from.keys()) if (key != without) put(key, from.get(key))
        }

        private const val MARK = "prompt_cache_breakpoint"

        /** Compares values, because Android's JSON objects have no comparison of their own. */
        private fun same(a: Any?, b: Any?): Boolean = when {
            a is JSONObject && b is JSONObject -> a.length() == b.length() && a.keys().asSequence().all { b.has(it) && same(a.get(it), b.get(it)) }
            a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { same(a.get(it), b.get(it)) }
            a is Number && b is Number -> a.toDouble() == b.toDouble()
            else -> a == b
        }
    }
}
