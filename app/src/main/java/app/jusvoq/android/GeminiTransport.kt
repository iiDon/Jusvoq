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
import org.json.JSONObject
import java.io.IOException

internal fun geminiContent(reply: JSONObject): JSONObject? {
    val candidate = reply.optJSONArray("candidates")?.optJSONObject(0) ?: return null
    if (candidate.optString("finishReason") != "STOP") throw ActionFailed("Incomplete model response")
    return candidate.optJSONObject("content")
}

/** Only a rejected HTTP request can switch models. Never restart a stream after reading its body. */
internal suspend fun geminiStream(
    http: OkHttpClient,
    model: String,
    fallback: String,
    requireStop: Boolean,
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
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val event = JSONObject(line.drop(5))
                    if (event.has("error")) throw ActionFailed("Model stream interrupted")
                    val candidate = event.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    val reason = candidate.optString("finishReason")
                    if (reason.isNotEmpty() && reason != "STOP") throw ActionFailed("Incomplete model response")
                    val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                    if (parts != null) for (i in 0 until parts.length()) {
                        ensureActive()
                        val part = parts.getJSONObject(i)
                        if (!part.optBoolean("thought")) part.optString("text").takeIf(String::isNotEmpty)?.let(onText)
                    }
                    if (reason == "STOP") return@withContext
                }
                // The local debug fixture predates finishReason. Production always requires STOP.
                if (requireStop) throw ActionFailed("Incomplete model stream")
                return@withContext
            }
        } catch (_: IOException) {
            ensureActive()
            throw ActionFailed("no connection to $id")
        } finally {
            watcher.cancel()
        }
    }
}

internal fun geminiRequest(
    system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, model: String, vision: Boolean, medium: Boolean,
): String {
    val contents = JSONArray()
    turns.forEachIndexed { i, t ->
        val c = JSONObject(t.content.toString())
        val parts = c.optJSONArray("parts") ?: return@forEachIndexed
        for (k in 0 until parts.length()) {
            val p = parts.getJSONObject(k)
            if (i < turns.lastIndex) p.optJSONObject("functionResponse")?.optJSONObject("response")?.let {
                if (it.has("screen")) it.put("screen", "(old screen, gone)")
            }
            // A signature belongs to the model that wrote it; another model gets the documented stand-in.
            if (t.model != null && t.model != model && p.has("thoughtSignature")) p.put("thoughtSignature", "skip_thought_signature_validator")
        }
        if (i == turns.lastIndex && vision && jpeg != null) {
            parts.put(JSONObject().put("text", "[picture of the screen now]"))
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", jpeg)))
        }
        contents.put(c)
    }
    return JSONObject()
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        .put("contents", contents)
        .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
        .put("generationConfig", JSONObject().put("maxOutputTokens", 4000)
            .put("thinkingConfig", JSONObject().put("thinkingLevel", if (medium) "medium" else "low")))
        .toString()
}

/** Emit complete commands immediately. Only a successful stream can flush the final unterminated line. */
internal class PlannerLines(private val emit: (String) -> Unit) {
    private val buffer = StringBuilder()

    fun append(piece: String) {
        buffer.append(piece)
        while (true) {
            val end = buffer.indexOf("\n")
            if (end < 0) return
            emit(buffer.substring(0, end))
            buffer.delete(0, end + 1)
        }
    }

    fun finish() {
        if (buffer.isNotBlank()) emit(buffer.toString())
        buffer.clear()
    }
}
