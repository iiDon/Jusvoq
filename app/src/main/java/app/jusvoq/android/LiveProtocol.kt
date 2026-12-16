package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

class ToolCall(val id: String, val name: String, val args: JSONObject)

/** One server message, flattened. */
class ServerMessage(
    val ready: Boolean,
    val audio: List<String>,
    val userText: String,
    val agentText: String,
    val interrupted: Boolean,
    val turnDone: Boolean,
    val calls: List<ToolCall>,
    val cancelled: List<String>,
    val goAway: Boolean,
    val handle: String?,
    val error: String?,
    val tokens: Int,
)

/** Gemini Live wire format (BidiGenerateContent). */
object LiveProtocol {
    const val URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    private fun obj(vararg p: Pair<String, Any?>) = JSONObject().apply { p.forEach { (k, v) -> put(k, v) } }

    fun setup(model: String, system: String, tools: JSONArray, thinking: String, handle: String?): String {
        val gen = obj("responseModalities" to JSONArray(listOf("AUDIO")), "mediaResolution" to "MEDIA_RESOLUTION_MEDIUM")
        gen.put("thinkingConfig", obj("thinkingLevel" to thinking))
        // The model must see what one step did before it decides the next. Only the quick mode can be told to
        // wait; in the thinking modes CallService turns away a step that comes too early.
        if (thinking == "MINIMAL") for (i in 0 until tools.length()) tools.getJSONObject(i).put("behavior", "BLOCKING")
        return obj(
            "setup" to obj(
                "model" to "models/" + model.removePrefix("models/"),
                "generationConfig" to gen,
                "systemInstruction" to obj("parts" to JSONArray().put(obj("text" to system))),
                "tools" to JSONArray().put(obj("functionDeclarations" to tools)),
                "inputAudioTranscription" to JSONObject(),
                "outputAudioTranscription" to JSONObject(),
                "realtimeInputConfig" to obj("automaticActivityDetection" to obj("silenceDurationMs" to 650)),
                // Without these, a call with video ends after 2 minutes or when the socket is replaced.
                "contextWindowCompression" to obj("slidingWindow" to JSONObject()),
                "sessionResumption" to JSONObject().apply { handle?.let { put("handle", it) } },
            )
        ).toString()
    }

    fun audio(base64: String) =
        obj("realtimeInput" to obj("audio" to obj("mimeType" to "audio/pcm;rate=16000", "data" to base64))).toString()

    fun image(base64: String) =
        obj("realtimeInput" to obj("video" to obj("mimeType" to "image/jpeg", "data" to base64))).toString()

    fun text(t: String) = obj("realtimeInput" to obj("text" to t)).toString()

    fun toolResult(call: ToolCall, result: JSONObject): String {
        val r = obj("id" to call.id, "name" to call.name, "response" to result)
        return obj("toolResponse" to obj("functionResponses" to JSONArray().put(r))).toString()
    }

    private fun JSONArray?.indexes() = 0 until (this?.length() ?: 0)

    fun parse(raw: String): ServerMessage {
        val m = JSONObject(raw)
        val sc = m.optJSONObject("serverContent")
        val parts = sc?.optJSONObject("modelTurn")?.optJSONArray("parts")
        val fc = m.optJSONObject("toolCall")?.optJSONArray("functionCalls")
        val ids = m.optJSONObject("toolCallCancellation")?.optJSONArray("ids")
        val resumption = m.optJSONObject("sessionResumptionUpdate")
        return ServerMessage(
            ready = m.has("setupComplete"),
            audio = parts.indexes().mapNotNull {
                parts!!.optJSONObject(it)?.optJSONObject("inlineData")?.optString("data")?.takeIf(String::isNotEmpty)
            },
            userText = sc?.optJSONObject("inputTranscription")?.optString("text").orEmpty(),
            agentText = sc?.optJSONObject("outputTranscription")?.optString("text").orEmpty(),
            interrupted = sc?.optBoolean("interrupted") == true,
            turnDone = sc?.optBoolean("turnComplete") == true,
            calls = fc.indexes().map {
                val c = fc!!.getJSONObject(it)
                ToolCall(c.optString("id"), c.optString("name"), c.optJSONObject("args") ?: JSONObject())
            },
            cancelled = ids.indexes().map { ids!!.getString(it) },
            goAway = m.has("goAway"),
            handle = resumption?.takeIf { it.optBoolean("resumable") }?.optString("newHandle")?.takeIf(String::isNotEmpty),
            error = m.optJSONObject("error")?.let { it.optString("message").ifEmpty { it.optString("status", "error") } },
            tokens = m.optJSONObject("usageMetadata")?.optInt("totalTokenCount") ?: 0,
        )
    }
}
