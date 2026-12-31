package app.jusvoq.android

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OpenAI's Responses API, used for a ChatGPT plan and for GPT-6 models with an API key.
 * Request and event shapes: developers.openai.com/api/docs/guides/function-calling and
 * developers.openai.com/api/reference/resources/responses/streaming-events.
 */
internal object ResponsesApi {
    /** Function tools travel in one namespace: a ChatGPT plan request rejects them at the top level. */
    const val NAMESPACE = "phone"

    /** Reasoning items and message phases must go back exactly as the model wrote them during a tool round trip. */
    private const val REPLAY = "responses_output"

    private val family = Regex("gpt-(\\d+)(?:[.-].*)?")

    private fun major(model: String) = family.matchEntire(model)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** GPT-6 models call tools through this API only. Older saved models keep Chat Completions. */
    fun required(model: String) = major(model) >= 6

    private val version = Regex("gpt-(\\d+)(?:\\.(\\d+))?(?:-.*)?")

    /** GPT-5.6 and later accept explicit cache breakpoints (developers.openai.com/api/docs/guides/prompt-caching). */
    fun breakpoints(model: String): Boolean {
        val (major, minor) = version.matchEntire(model)?.destructured ?: return false
        return (major.toIntOrNull() ?: 0) * 1000 + (minor.toIntOrNull() ?: 0) >= 5006
    }

    /** Every reasoning GPT since 5 documents low and medium, except the pro and chat variants. */
    fun reasons(model: String) = major(model) >= 5 && "-pro" !in model && "chat" !in model

    private const val UPDATE = "configuration_update"
    private const val TRY_AGAIN = "[the last step failed or changed nothing: check its result, then choose another way]"

    /**
     * GPT-6 and later can change the reasoning effort inside a conversation. Changing the request's own field instead can
     * rewrite the start of the prompt, and nothing cached matches then (developers.openai.com/api/docs/guides/prompt-caching).
     */
    fun updates(model: String) = major(model) >= 6

    /** Models that refused such an update, until the app closes or the user signs out. */
    val fixedEffort: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun harder(payload: JSONObject) = payload.getJSONArray("contents").objects().any { it.optBoolean(HARDER) }

    /** True when the server refused [body] because of its effort update, null when it did not say why. */
    fun refusedUpdate(e: ResponsesError, body: JSONObject): Boolean? {
        if (e.status != 400) return false
        if (e.param.isEmpty()) return null
        val index = Regex("^input\\[(\\d+)]").find(e.param)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        return body.getJSONArray("input").optJSONObject(index)?.optString("type") == UPDATE
    }

    /**
     * [payload] is the app's one transcript format. Only fields a ChatGPT plan request accepts are written.
     * [search] adds OpenAI's web search beside the phone tools, never to a request without them.
     * An [APPEND_ONLY] payload carries its rules in a first developer message: from GPT-6.2 on, top-level instructions
     * are read after the input and never cached (developers.openai.com/api/docs/guides/prompt-caching).
     * [breakpoints] marks where its reusable parts end. Without it only the marks are missing, the layout is the same.
     * A [HARDER] turn raises the effort with an update in its place. Without [updates] the whole request asks for more.
     */
    fun encode(
        payload: JSONObject, model: String, vision: Boolean, reasoning: Boolean = reasons(model), search: Boolean = false,
        breakpoints: Boolean = breakpoints(model), updates: Boolean = updates(model),
    ): JSONObject {
        val input = JSONArray()
        val rules = payload.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        val body = JSONObject().put("model", model).put("store", false).put("stream", true).put("input", input)
        if (payload.optBoolean(APPEND_ONLY)) input.put(developer(rules, breakpoints)) else body.put("instructions", rules)
        if (reasoning) {
            val level = payload.optJSONObject("generationConfig")?.optJSONObject("thinkingConfig")?.optString("thinkingLevel")
            body.put("reasoning", JSONObject().put("effort", if (level == "medium" || !updates && harder(payload)) "medium" else "low"))
        }
        val declarations = declared(payload)
        if (declarations.isNotEmpty()) {
            val tools = JSONArray()
            for (tool in declarations) {
                tools.put(JSONObject().put("type", "function").put("name", tool.getString("name"))
                    .put("description", tool.optString("description"))
                    .put("parameters", tool.optJSONObject("parameters")
                        ?: JSONObject().put("type", "object").put("properties", JSONObject()))
                    // The schemas have optional fields, which strict mode does not allow.
                    .put("strict", false))
            }
            body.put("tools", JSONArray().put(JSONObject().put("type", "namespace").put("name", NAMESPACE)
                .put("description", "Tools that read and operate the user's phone.").put("tools", tools)))
            if (search) body.getJSONArray("tools").put(WebSearch.tool())
        }
        for (turn in payload.getJSONArray("contents").objects()) {
            turn.optString(APP_LINE).takeIf { it.isNotEmpty() }?.let { input.put(developer(it)) }
            if (turn.getString("role") == "model") model(turn, input)
            else user(turn, vision, input, breakpoints, reasoning && updates && turn.optBoolean(HARDER))
        }
        return body
    }

    /** For the rules, with their framed context data, and the time. Never for a request, a screen or a tool result. */
    private fun developer(text: String, breakpoint: Boolean = false) = JSONObject().put("type", "message").put("role", "developer")
        .put("content", JSONArray().put(text(text, breakpoint)))

    private fun text(text: String, breakpoint: Boolean) = JSONObject().put("type", "input_text").put("text", text)
        .apply { if (breakpoint) put("prompt_cache_breakpoint", JSONObject().put("mode", "explicit")) }

    fun declared(payload: JSONObject): List<JSONObject> =
        payload.optJSONArray("tools")?.optJSONObject(0)?.optJSONArray("functionDeclarations")?.objects().orEmpty()

    private fun model(turn: JSONObject, input: JSONArray) {
        turn.optJSONArray(REPLAY)?.let { items ->
            items.objects().forEach(input::put)
            return
        }
        for (part in turn.getJSONArray("parts").objects()) {
            val call = part.optJSONObject("functionCall")
            if (call != null) {
                input.put(JSONObject().put("type", "function_call").put("call_id", call.getString("id"))
                    .put("namespace", NAMESPACE).put("name", call.getString("name"))
                    .put("arguments", call.getJSONObject("args").toString()))
            } else if (part.optString("text").isNotBlank()) {
                input.put(JSONObject().put("type", "message").put("role", "assistant").put("content", part.getString("text")))
            }
        }
    }

    private fun user(turn: JSONObject, vision: Boolean, input: JSONArray, breakpoints: Boolean, harder: Boolean) {
        val content = JSONArray()
        for (part in turn.getJSONArray("parts").objects()) {
            when {
                part.has("functionResponse") -> {
                    val result = part.getJSONObject("functionResponse")
                    input.put(JSONObject().put("type", "function_call_output").put("call_id", result.getString("id"))
                        .put("output", result.getJSONObject("response").toString()))
                }
                part.has("inline_data") -> {
                    val data = part.getJSONObject("inline_data")
                    if (data.getString("mime_type") != "image/jpeg") throw ActionFailed("Use text input for this provider")
                    if (vision) content.put(JSONObject().put("type", "input_image").put("detail", "auto")
                        .put("image_url", "data:image/jpeg;base64,${data.getString("data")}"))
                }
                part.optString("text").isNotBlank() ->
                    content.put(text(part.getString("text"), breakpoints && part.optBoolean(BREAKPOINT)))
            }
        }
        // The documented place of an update is right before a user message.
        if (harder) {
            input.put(JSONObject().put("type", UPDATE).put("reasoning", JSONObject().put("effort", "medium")))
            if (content.length() == 0) content.put(text(TRY_AGAIN, false))
        }
        if (content.length() > 0) input.put(JSONObject().put("type", "message").put("role", "user").put("content", content))
    }

    internal val REPLAYED = listOf("type", "id", "status", "role", "phase", "content", "summary", "encrypted_content",
        "call_id", "namespace", "name", "arguments", "action")

    /** Copies the documented fields only, so an unknown field in a reply is never sent back. */
    private fun replay(item: JSONObject) = JSONObject().apply {
        for (key in REPLAYED) {
            if (!item.isNull(key)) put(key, item.get(key))
        }
    }

    /** With [search] the text may cite web pages. The user gets it without links; the replayed items keep them. */
    fun result(items: List<JSONObject>, search: Boolean = false): JSONObject {
        val parts = JSONArray()
        val ids = mutableSetOf<String>()
        val calls = items.any { it.optString("type") == "function_call" }
        // A progress note before the real answer is not part of the answer.
        val answered = !calls && items.any { it.optString("phase") == "final_answer" }
        var spoke = false
        for (item in items) when (item.optString("type")) {
            "message" -> {
                val text = messageText(item).let { if (search) WebSearch.spoken(it) else it }
                if (text.isNotEmpty() && !(answered && item.optString("phase") == "commentary")) {
                    parts.put(JSONObject().put("text", if (spoke) "\n$text" else text))
                    spoke = true
                }
            }
            "function_call" -> {
                val id = item.opt("call_id") as? String
                val name = item.opt("name") as? String
                if (id.isNullOrBlank() || !ids.add(id) || name.isNullOrBlank()) throw ActionFailed("Invalid tool call")
                if (!item.isNull("namespace") && item.opt("namespace") != NAMESPACE) throw ActionFailed("Invalid tool call")
                val args = modelObject(item.opt("arguments") as? String ?: throw ActionFailed("Invalid tool call"))
                parts.put(JSONObject().put("functionCall", JSONObject().put("id", id).put("name", name).put("args", args)))
            }
        }
        if (parts.length() == 0) throw ActionFailed("Empty model response")
        return JSONObject().put("role", "model").put("parts", parts).put(REPLAY, JSONArray(items.map(::replay)))
    }

    /** The items the next request repeats for [reply]. */
    fun replayed(reply: JSONObject): List<JSONObject> = reply.optJSONArray(REPLAY)?.objects().orEmpty()

    /** The pages cited by the part of [reply] that the user sees. */
    fun sources(reply: JSONObject): List<Source> {
        val messages = reply.optJSONArray(REPLAY)?.objects().orEmpty().filter { it.optString("type") == "message" }
        val final = messages.filter { it.optString("phase") == "final_answer" }
        return WebSearch.sources(final.ifEmpty { messages }.flatMap(WebSearch::annotations))
    }

    fun messageText(item: JSONObject): String {
        val content = item.optJSONArray("content") ?: throw ActionFailed("Invalid model response")
        return content.objects().joinToString("") {
            when (it.optString("type")) {
                "output_text" -> it.opt("text") as? String ?: throw ActionFailed("Invalid model response")
                "refusal" -> throw ActionFailed("Model declined the request")
                else -> throw ActionFailed("Invalid model response")
            }
        }
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
}

/** Token counts of one response, and nothing else from it. */
internal class TokenUsage(val input: Int, val cached: Int, val output: Int) {
    override fun toString() = "input=$input cached=$cached output=$output"

    companion object {
        fun of(usage: JSONObject?): TokenUsage? = usage?.let {
            TokenUsage(it.optInt("input_tokens"), it.optJSONObject("input_tokens_details")?.optInt("cached_tokens") ?: 0, it.optInt("output_tokens"))
        }
    }
}

/** A refusal by the server. Holds the facts support needs and never the server's own message, which may quote the request. */
internal class ResponsesError(val status: Int, code: String, param: String, requestId: String) :
    ActionFailed(if (status > 0) "Provider HTTP $status" else "Model response failed") {
    val code = clean(code)
    val param = clean(param)
    val requestId = clean(requestId)

    /** Safe to show: a status, a machine code and a request ID. */
    val detail get() = listOf(if (status > 0) "HTTP $status" else "", code, requestId).filter(String::isNotEmpty).joinToString(" · ")

    private fun clean(s: String) = s.takeIf { it.length <= 100 && safe.matches(it) }.orEmpty()

    companion object {
        private val safe = Regex("[A-Za-z0-9_.\\[\\]-]+")

        /** Not every refusal has an error object: admission can answer {"detail": "..."}. */
        fun of(status: Int, body: String, requestId: String): ResponsesError {
            val error = runCatching { JSONObject(body) }.getOrNull()?.let { it.optJSONObject("error") ?: it }
            return ResponsesError(status, error?.opt("code") as? String ?: "", error?.opt("param") as? String ?: "", requestId)
        }
    }
}

/**
 * Reads the events of one response. Text reaches [onText] as it arrives. Tool calls are only in [result],
 * which exists after response.completed and only when every item was finished.
 */
internal class ResponsesReader(
    private val allowTools: Boolean, private val allowSearch: Boolean = false, private val live: LiveReply? = null, private val onText: (String) -> Unit = {},
) {
    private class Item(val type: String) {
        /** What the server called a message when it began: "commentary", "final_answer" or nothing. */
        var phase = ""
        val streamed = StringBuilder()
        var done: JSONObject? = null
    }

    private val items = java.util.TreeMap<Int, Item>()
    private var speaking: Item? = null
    /** The one message that may be read while it arrives. */
    private var answer: Item? = null
    private var size = 0
    var usage: TokenUsage? = null
        private set

    init { live?.open(allowSearch) }

    /**
     * `phase` labels a message as intermediate commentary, such as a preamble before a tool call, or as the final answer
     * (developers.openai.com/api/reference/resources/responses/streaming-events, developers.openai.com/api/docs/guides/reasoning).
     * It is optional. Only a message that has it from its first event is read early, and never beside a tool call.
     */
    private fun began(item: Item, phase: String) {
        item.phase = phase
        if (item.type == "function_call") { answer = null; live?.withdraw() }
        if (item.type != "message" || phase == "commentary") return
        val alone = items.values.all { it === item || it.type != "function_call" && (it.type != "message" || it.phase == "commentary") }
        if (alone && phase == "final_answer") answer = item else { answer = null; live?.hold() }
    }

    private fun invalid(): Nothing = throw ActionFailed("Invalid model response")

    private fun JSONObject.index(): Int = (opt("output_index") as? Int)?.takeIf { it >= 0 } ?: invalid()

    private fun open(index: Int, type: String, phase: String = ""): Item {
        if (type !in setOf("message", "reasoning", "function_call") && !(allowSearch && type == WebSearch.CALL)) invalid()
        if (type == "function_call" && !allowTools) throw ActionFailed("Unexpected planner tool call")
        return items[index]?.also { if (it.type != type || it.done != null) invalid() } ?: Item(type).also { items[index] = it; began(it, phase) }
    }

    private fun say(item: Item, text: String) {
        if (text.isEmpty()) return
        size += text.length
        if (size > 1_000_000) throw ActionFailed("Provider response too large")
        // Two messages are two lines. Without this the end of one command joins the start of the next.
        val last = speaking
        // That line break also commits the first message's last line, so the first message must be finished.
        if (last != null && last !== item && last.done == null) invalid()
        if (last != null && last !== item && !last.streamed.endsWith("\n")) onText("\n")
        speaking = item
        item.streamed.append(text)
        onText(text)
        if (item === answer) live?.text(text)
    }

    /** True once the response is complete. Any other ending throws. */
    fun accept(event: JSONObject): Boolean {
        when (event.optString("type")) {
            "response.output_item.added" -> {
                val index = event.index()
                if (items.containsKey(index)) invalid()
                val item = event.optJSONObject("item") ?: invalid()
                open(index, item.optString("type"), item.opt("phase") as? String ?: "")
            }
            "response.output_text.delta" -> say(open(event.index(), "message"), event.opt("delta") as? String ?: invalid())
            "response.refusal.delta", "response.refusal.done" -> throw ActionFailed("Model declined the request")
            "response.output_item.done" -> finish(event.index(), event.optJSONObject("item") ?: invalid())
            "response.completed" -> {
                complete(event.optJSONObject("response") ?: invalid())
                return true
            }
            "response.incomplete", "response.cancelled" -> throw ActionFailed("Incomplete model response")
            "response.failed" -> throw failure(event.optJSONObject("response")?.optJSONObject("error"))
            "error" -> throw failure(event.optJSONObject("error") ?: event)
        }
        return false
    }

    private fun failure(error: JSONObject?) =
        ResponsesError(0, error?.opt("code") as? String ?: "", error?.opt("param") as? String ?: "", "")

    private fun finish(index: Int, value: JSONObject) {
        val item = open(index, value.optString("type"))
        // A failed search is not a failed answer: the model sees it and goes on.
        if (item.type != WebSearch.CALL && !value.isNull("status") && value.opt("status") != "completed") throw ActionFailed("Incomplete model response")
        if (item.type == "message") {
            if (value.has("role") && value.opt("role") != "assistant") throw ActionFailed("Unexpected model response role")
            val text = ResponsesApi.messageText(value)
            if (item === answer && !value.isNull("phase") && value.opt("phase") != "final_answer") { answer = null; live?.withdraw() }
            if (item.streamed.isEmpty()) say(item, text) else if (!item.streamed.contentEquals(text)) invalid()
        }
        item.done = value
    }

    private fun complete(response: JSONObject) {
        if (!response.isNull("error") || !response.isNull("incomplete_details") ||
            (!response.isNull("status") && response.opt("status") != "completed") || items.values.any { it.done == null }
        ) throw ActionFailed("Incomplete model response")
        usage = TokenUsage.of(response.optJSONObject("usage"))
        // The final snapshot can omit its output. When it lists tool calls they must be the ones that were streamed.
        val output = response.optJSONArray("output") ?: return
        if (output.length() == 0) return
        val listed = (0 until output.length()).mapNotNull(output::optJSONObject)
            .filter { it.optString("type") == "function_call" }.map { it.optString("call_id") }
        if (listed != items.values.filter { it.type == "function_call" }.map { it.done!!.optString("call_id") }) invalid()
    }

    fun result() = ResponsesApi.result(items.values.map { it.done ?: invalid() }, allowSearch)
}

/** One request and its stream. Never retried here: text may already have run as commands. */
internal suspend fun responsesStream(
    http: OkHttpClient, request: Request, allowTools: Boolean, onText: (String) -> Unit = {}, allowSearch: Boolean = false,
    onUsage: (TokenUsage) -> Unit = {},
): JSONObject = withContext(Dispatchers.IO) {
    val call = http.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .readTimeout(40, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build().newCall(request)
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
    var answered = false
    val clock = coroutineContext[ModelClock]
    try {
        clock?.sent(socket = false)
        call.execute().use { response ->
            answered = true
            if (!response.isSuccessful) throw refused(response)
            val reader = ResponsesReader(allowTools, allowSearch, coroutineContext[LiveReply]) { ensureActive(); onText(it) }
            val source = response.body.source()
            while (true) {
                ensureActive()
                val event = source.nextEvent()
                clock?.event(event.optString("type"))
                if (reader.accept(event)) break
            }
            reader.usage?.let(onUsage)
            reader.result()
        }
    } catch (_: EOFException) {
        ensureActive()
        throw ActionFailed("Incomplete model response")
    } catch (_: JSONException) {
        ensureActive()
        throw ActionFailed("Invalid model response")
    } catch (_: IOException) {
        ensureActive()
        throw if (answered) ActionFailed("Provider connection interrupted") else ProviderOffline()
    } finally {
        watcher.cancel()
    }
}

/** No answer arrived at all, so nothing was started by this request. */
internal class ProviderOffline : ActionFailed("Provider connection failed")

private fun refused(response: Response): ResponsesError {
    // The status alone is enough when the body cannot be read.
    val body = runCatching {
        val source = response.body.source()
        source.request(64_000)
        source.buffer.readUtf8(minOf(source.buffer.size, 64_000L))
    }.getOrDefault("")
    return ResponsesError.of(response.code, body, response.header("x-request-id").orEmpty())
}
