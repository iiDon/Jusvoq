package app.jusvoq.android

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException

// An SSE message is committed by the blank line, never by EOF or a single data line.
private const val MAX_EVENT_BYTES = 2_000_000L

internal suspend fun okio.BufferedSource.nextEvent(): JSONObject {
    val data = StringBuilder()
    var remaining = MAX_EVENT_BYTES
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val line = readUtf8LineStrict(remaining)
        if (line.isEmpty()) {
            if (data.isNotEmpty()) {
                // A missing blank line can join a command and a later error in one event.
                return modelObject(data.toString())
            }
            remaining = MAX_EVENT_BYTES
            continue
        }
        remaining -= line.toByteArray().size + 1L
        if (remaining < 0) throw ActionFailed("Model event too large")
        if (!line.startsWith("data:")) continue
        if (data.isNotEmpty()) data.append('\n')
        data.append(line.substring(5).removePrefix(" "))
    }
}

// Blocked feedback can arrive without candidates. Check it before skipping metadata.
private fun JSONObject.singleCandidate(): JSONObject? {
    if (has("error")) throw ActionFailed("Model response interrupted")
    if (has("promptFeedback")) {
        val feedback = optJSONObject("promptFeedback") ?: throw ActionFailed("Invalid model feedback")
        if (feedback.has("blockReason")) throw ActionFailed("Model request blocked")
    }
    if (!has("candidates")) return null
    val candidates = optJSONArray("candidates") ?: throw ActionFailed("Invalid model candidates")
    if (candidates.length() == 0) return null
    if (candidates.length() != 1) throw ActionFailed("Unexpected model candidates")
    val candidate = candidates.optJSONObject(0) ?: throw ActionFailed("Invalid model candidate")
    if (candidate.has("index") && candidate.opt("index") != 0) {
        throw ActionFailed("Unexpected model candidate index")
    }
    // A stream may omit the role on later fragments. Never append a different speaker.
    val content = candidate.optJSONObject("content")
    if (content != null && content.has("role") && content.opt("role") != "model") {
        throw ActionFailed("Unexpected model response role")
    }
    return candidate
}

private fun JSONArray.checkedPart(index: Int): JSONObject {
    val part = optJSONObject(index) ?: throw ActionFailed("Invalid model part")
    // Tool results come from the client, never from a model candidate.
    if (part.has("functionResponse")) throw ActionFailed("Unexpected tool response")
    if (part.has("thought") && part.opt("thought") !is Boolean) throw ActionFailed("Invalid model part")
    if (part.has("text") && part.opt("text") !is String) throw ActionFailed("Invalid model part")
    return part
}

// Both Gemini transports execute whole calls. Never interpret a fragment as a default argument.
internal fun JSONObject.hasCompleteArguments(): Boolean {
    if (has("willContinue") && opt("willContinue") != false) return false
    if (has("will_continue") && opt("will_continue") != false) return false
    if (has("partialArgs") && optJSONArray("partialArgs")?.length() != 0) return false
    if (has("partial_args") && optJSONArray("partial_args")?.length() != 0) return false
    return !has("args") || optJSONObject("args") != null
}

internal fun geminiContent(body: String): JSONObject? = geminiContent(modelObject(body))

internal fun geminiContent(reply: JSONObject): JSONObject? {
    val candidate = reply.singleCandidate() ?: return null
    if (candidate.optString("finishReason") != "STOP") throw ActionFailed("Incomplete model response")
    val content = candidate.optJSONObject("content") ?: return null
    val parts = content.optJSONArray("parts") ?: throw ActionFailed("Invalid model response")
    val ids = mutableSetOf<String>()
    for (i in 0 until parts.length()) {
        val part = parts.checkedPart(i)
        if (!part.has("functionCall")) continue
        val call = part.optJSONObject("functionCall") ?: throw ActionFailed("Invalid tool call")
        if (call.has("id")) {
            val id = call.opt("id") as? String
            if (id.isNullOrBlank() || !ids.add(id)) throw ActionFailed("Invalid tool call ID")
        }
        if (part.optBoolean("thought") || part.has("text") || (call.opt("name") as? String).isNullOrBlank() ||
            !call.hasCompleteArguments()
        ) throw ActionFailed("Invalid tool call")
    }
    return content
}

// A callback can execute a command immediately. Validate the entire parts array
// before exposing even its first complete line.
private suspend fun streamFragments(candidate: JSONObject): List<String> {
    if (!candidate.has("content")) return emptyList()
    val content = candidate.getJSONObject("content")
    if (!content.has("parts")) return emptyList()
    val parts = content.getJSONArray("parts")
    val context = kotlinx.coroutines.currentCoroutineContext()
    return (0 until parts.length()).mapNotNull { i ->
        context.ensureActive()
        val part = parts.checkedPart(i)
        if (part.has("functionCall")) throw ActionFailed("Unexpected planner tool call")
        if (part.optBoolean("thought")) null else part.optString("text").takeIf(String::isNotEmpty)
    }
}

/** A model that cannot answer now. [limit] marks a quota answer, so callers rest that model longer. */
internal class GeminiBusy(message: String, val limit: Boolean = false) : Exception(message)

/** One buffered request. The caller owns any retry, and nothing is dispatched from a response that fails here. */
internal suspend fun geminiOnce(http: OkHttpClient, request: Request, model: String): JSONObject =
    withContext(Dispatchers.IO) {
        val call = http.newCall(request)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                val text = r.body.string()
                if (r.code in setOf(429, 500, 502, 503, 504)) {
                    throw GeminiBusy("model $model answered HTTP ${r.code} (busy, or the key's limit is used up)", r.code == 429)
                }
                if (!r.isSuccessful) throw ActionFailed("model $model answered HTTP ${r.code}")
                geminiContent(text) ?: throw GeminiBusy("model $model gave no answer")
            }
        } catch (_: IOException) {
            ensureActive()
            throw GeminiBusy("no connection to $model")
        } finally {
            watcher.cancel()
        }
    }

/** Only a rejected HTTP request can switch models. Never restart a stream after reading its body. */
internal suspend fun geminiStream(
    http: OkHttpClient,
    model: String,
    fallback: String,
    request: (String) -> Request,
    onText: (String) -> Unit,
) = withContext(Dispatchers.IO) {
    for (id in listOf(model, fallback).distinct()) {
        ensureActive()
        val call = http.newCall(request(id))
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            val response = call.execute()
            if (response.code in setOf(429, 500, 502, 503, 504) && id != fallback) {
                response.close()
                continue
            }
            response.use {
                if (!it.isSuccessful) throw ActionFailed("model $id answered HTTP ${it.code}")
                val source = it.body.source()
                while (true) {
                    ensureActive()
                    val candidate = source.nextEvent().singleCandidate() ?: continue
                    val reason = candidate.optString("finishReason")
                    if (candidate.has("finishReason") && reason != "STOP") throw ActionFailed("Incomplete model response")
                    for (fragment in streamFragments(candidate)) {
                        ensureActive()
                        onText(fragment)
                    }
                    if (reason == "STOP") return@withContext
                }
            }
        } catch (_: EOFException) {
            ensureActive()
            throw ActionFailed("Incomplete or oversized model event")
        } catch (_: JSONException) {
            ensureActive()
            throw ActionFailed("Invalid model event")
        } catch (_: IOException) {
            ensureActive()
            throw ActionFailed("no connection to $id")
        } finally {
            watcher.cancel()
        }
    }
}

/**
 * Thinking counts inside this limit, so a small one can cut an answer short. It costs nothing unless used,
 * and still ends a reply that never stops.
 */
internal const val MAX_OUTPUT_TOKENS = 16_384

/** Marks a payload whose past must stay as it was sent. Only [ResponsesApi] reads it. */
internal const val APPEND_ONLY = "append_only"

/** The app's own line before a user turn of such a payload. */
internal const val APP_LINE = "app_line"

/** On a text part of such a payload: everything up to here comes back unchanged in the next request. */
internal const val BREAKPOINT = "breakpoint"

/** On a turn of such a payload: from here on the model should think harder. */
internal const val HARDER = "harder"

/** Stands before the newest picture, and stays without it in later requests. */
internal const val PICTURE_MARKER = "[picture of the screen at this step]"

/**
 * How many characters of screens one request keeps before all old ones are dropped together. That is about ten
 * ordinary screens, so most requests never drop any, and still only some 6,000 tokens and a third of one picture's
 * upload. More would mostly be numbers that [ScreenReader] refuses, because it knows the last three screens only.
 */
internal const val KEPT_TEXT = 24_000

/** How long the screen of this turn is, or null when it has none. */
private fun Turn.screenSize(): Int? {
    val parts = content.optJSONArray("parts") ?: JSONArray()
    val screens = (0 until parts.length()).mapNotNull {
        parts.getJSONObject(it).optJSONObject("functionResponse")?.optJSONObject("response")?.takeIf { r -> r.has("screen") }?.optString("screen")
    } + listOfNotNull(observation)
    return if (screens.isEmpty()) null else screens.sumOf { it.length }
}

/**
 * The first turn that still shows its screen. It moves only when [KEPT_TEXT] is full, not with every step.
 * A last turn without a screen of its own keeps none, or an old one would pass for the current one.
 */
private fun firstKept(turns: List<Turn>): Int {
    if (turns.lastOrNull()?.screenSize() == null) return turns.lastIndex
    var from = 0
    var size = 0
    turns.forEachIndexed { i, turn ->
        val more = turn.screenSize() ?: return@forEachIndexed
        if (size + more > KEPT_TEXT) { from = i; size = 0 }
        size += more
    }
    return from
}

/**
 * The app's one transcript format. Normally only the last turn shows a screen. With [append] a request repeats the one
 * before it and adds to the end, because a provider's prompt cache ends at the first change. Only the newest picture is
 * ever sent, after a marker that stays. Never for a private session.
 */
internal fun geminiRequest(
    system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, model: String, vision: Boolean, medium: Boolean,
    append: Boolean = false,
): String {
    val contents = JSONArray()
    val from = if (append) firstKept(turns) else turns.lastIndex
    val now = turns.lastOrNull { it.now != null }?.now
    val markers = ArrayList<JSONObject>()
    turns.forEachIndexed { i, t ->
        val c = JSONObject(t.content.toString())
        val parts = c.optJSONArray("parts") ?: return@forEachIndexed
        for (k in 0 until parts.length()) {
            val p = parts.getJSONObject(k)
            if (i < from) p.optJSONObject("functionResponse")?.optJSONObject("response")?.let {
                if (it.has("screen")) it.put("screen", "(old screen, gone)")
            }
            // A signature belongs to the model that wrote it; another model gets the documented stand-in.
            if (t.model != null && t.model != model && p.has("thoughtSignature")) p.put("thoughtSignature", "skip_thought_signature_validator")
        }
        // Keep screen labels separate from literal user text, even when a user
        // types a string that resembles the observation prefix.
        if (t.observation != null) {
            if (i >= from) parts.put(JSONObject().put("text", t.observation))
            else if (parts.length() == 0) parts.put(JSONObject().put("text", "(old screen, gone)"))
        }
        val picture = if (i == turns.lastIndex && vision && jpeg != null)
            JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", jpeg)) else null
        if (!append && picture != null) parts.put(JSONObject().put("text", "[picture of the screen now]")).put(picture)
        if (append && t.now != null) c.put(APP_LINE, t.now)
        if (append && t.harder && !medium) c.put(HARDER, true)
        contents.put(c)
        if (append && (picture != null || i < turns.lastIndex && t.pictured)) {
            val marker = JSONObject().put("text", PICTURE_MARKER).also(markers::add)
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(marker).apply { picture?.let(::put) }))
        }
    }
    // The last request ended its reusable part at the marker before this one, and the next one will look for this one.
    // A request without a picture needs none: the provider marks the end of its last message by itself.
    markers.takeLast(2).forEach { it.put(BREAKPOINT, true) }
    // Last in the instructions, so everything before the time stays the same from one request to the next.
    val rules = if (append || now == null) system else "$system\n$now"
    return JSONObject().apply { if (append) put(APPEND_ONLY, true) }
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", rules))))
        .put("contents", contents)
        .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
        .put("generationConfig", JSONObject().put("maxOutputTokens", MAX_OUTPUT_TOKENS)
            .put("thinkingConfig", JSONObject().put("thinkingLevel", if (medium) "medium" else "low")))
        .toString()
}

/** Emit complete commands immediately. Only a successful stream can flush the final unterminated line. */
internal class PlannerLines(private val emit: (String) -> Unit) {
    private val buffer = StringBuilder()

    fun append(piece: String) {
        // The buffered prefix has no newline. Scan only new text and keep just the unfinished tail.
        var start = 0
        while (start < piece.length) {
            val end = piece.indexOf('\n', start)
            if (end < 0) {
                buffer.append(piece, start, piece.length)
                return
            }
            if (buffer.isEmpty()) {
                emit(piece.substring(start, end))
            } else {
                buffer.append(piece, start, end)
                emit(buffer.toString())
                buffer.clear()
            }
            start = end + 1
        }
    }

    fun finish() {
        if (buffer.isNotBlank()) emit(buffer.toString())
        buffer.clear()
    }
}
