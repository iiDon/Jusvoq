package app.jusvoq.android

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Bind one transport to a session. No redirects, retries on other providers or cloud audio fallback. */
internal class PlannerProvider(
    private val provider: String,
    private val endpoint: String,
    val model: String,
    private val vision: Boolean,
) {
    private val claude = provider == "anthropic"

    // OpenAI's own GPT-6 models accept tools through the Responses API only. Compatible services keep Chat Completions.
    private val responses = provider == "openai" && endpoint.trim().trimEnd('/') == Prefs.defaultEndpoint("openai") &&
        ResponsesApi.required(model)

    /** See [ChatModel.keepsScreens]. */
    val keepsScreens get() = responses

    // These always think first, and that counts toward the output limit.
    private val thinks = claude && THINKING.containsMatchIn(model)

    private fun url(): okhttp3.HttpUrl {
        val suffix = when (provider) {
            "openai" -> if (responses) "/responses" else "/chat/completions"
            "anthropic" -> "/messages"
            else -> throw ActionFailed("Unknown model provider")
        }
        val base = endpoint.trim().toHttpUrlOrNull()
        if (base == null || !base.isHttps || base.username.isNotEmpty() || base.password.isNotEmpty() ||
            base.query != null || base.fragment != null
        ) throw ActionFailed("Use a valid HTTPS API base URL without credentials, query or fragment")
        val path = base.encodedPath.trimEnd('/')
        return base.newBuilder().encodedPath(if (path.endsWith(suffix)) path else path + suffix).build()
    }

    internal fun request(payload: JSONObject, key: String, updates: Boolean = true): Request {
        if (key.isBlank() || key.any { it.code !in 33..126 }) throw ActionFailed("Invalid provider key")
        if (model.isBlank()) throw ActionFailed("Set a model name")
        val req = Request.Builder().url(url())
        if (claude) req.header("x-api-key", key).header("anthropic-version", "2023-06-01")
        else req.header("Authorization", "Bearer $key")
        return req.post(encode(payload, updates).toString().toRequestBody("application/json".toMediaType())).build()
    }

    /** [onText] gets the text as it arrives when the route streams, and otherwise once the whole reply is valid. */
    suspend fun complete(http: OkHttpClient, payload: String, prefs: Prefs, onUsage: (TokenUsage) -> Unit = {},
        onText: (String) -> Unit = {}): JSONObject {
        val key = prefs.keyFor(provider, endpoint)
        if (prefs.endpoint != endpoint || prefs.provider != provider || prefs.plannerModel != model ||
            prefs.vision != vision
        ) throw ActionFailed("Model settings changed. Restart the session.")
        return exchange(http, JSONObject(payload), key, onUsage, onText)
    }

    internal suspend fun exchange(
        http: OkHttpClient, payload: JSONObject, key: String, onUsage: (TokenUsage) -> Unit = {}, onText: (String) -> Unit = {},
    ): JSONObject {
        val req = request(payload, key, updates = model !in ResponsesApi.fixedEffort)
        if (responses) {
            val tools = ResponsesApi.declared(payload).isNotEmpty()
            try {
                return responsesStream(http, req, tools, onText, onUsage = onUsage)
            } catch (e: ResponsesError) {
                // Refused before any output, so nothing ran. Once more with the effort of the whole request instead.
                if (!ResponsesApi.harder(payload) || !ResponsesApi.updates(model) || model in ResponsesApi.fixedEffort ||
                    ResponsesApi.refusedUpdate(e, encode(payload)) == false) throw e
                return responsesStream(http, request(payload, key, updates = false), tools, onText, onUsage = onUsage)
                    .also { ResponsesApi.fixedEffort += model }
            }
        }
        val result = suspendCancellableCoroutine<String> { continuation ->
            val call = http.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(40, TimeUnit.SECONDS).build().newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(ActionFailed("Provider connection failed")))
                }

                override fun onResponse(call: Call, response: Response) {
                    val content = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw ActionFailed("Provider HTTP ${it.code}")
                            val source = it.body.source()
                            if (source.request(2_000_001)) throw ActionFailed("Provider response too large")
                            source.readUtf8()
                        }
                    }
                    continuation.resumeWith(content.recoverCatching { error ->
                        if (error is IOException) throw ActionFailed("Provider connection interrupted")
                        throw error
                    })
                }
            })
        }
        val tools = payload.optJSONArray("tools")?.optJSONObject(0)?.optJSONArray("functionDeclarations")
        return decodeBody(result, allowTools = (tools?.length() ?: 0) > 0).also { reply ->
            for (part in reply.getJSONArray("parts").objects()) onText(part.optString("text"))
        }
    }

    // Chat Completions and Claude buffer one response. Validate it before Brain can consume any planner line.
    internal fun decodeBody(body: String, allowTools: Boolean): JSONObject = try {
        decode(modelObject(body), allowTools)
    } catch (_: JSONException) {
        throw ActionFailed("Invalid model response")
    }

    // The app keeps a single tool transcript. Convert it at the boundary so all providers
    // pass through the same command parser, screen refresh and confirmation gates.
    internal fun encode(payload: JSONObject, updates: Boolean = true): JSONObject {
        if (responses) return ResponsesApi.encode(payload, model, vision, updates = updates && ResponsesApi.updates(model))
        val messages = JSONArray()
        val body = JSONObject().put("model", model).put("messages", messages)
        val system = payload.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        if (claude) {
            body.put("system", system).put("max_tokens", if (thinks) MAX_OUTPUT_TOKENS else 4096)
            if (thinks) {
                val level = payload.optJSONObject("generationConfig")?.optJSONObject("thinkingConfig")?.optString("thinkingLevel")
                body.put("output_config", JSONObject().put("effort", if (level == "medium") "medium" else "low"))
            }
        } else {
            messages.put(message("system", system))
        }
        val declarations = payload.optJSONArray("tools")?.optJSONObject(0)?.optJSONArray("functionDeclarations")
        if (declarations != null && declarations.length() > 0) {
            val tools = JSONArray()
            for (tool in declarations.objects()) {
                val schema = tool.optJSONObject("parameters") ?: JSONObject().put("type", "object").put("properties", JSONObject())
                val f = JSONObject().put("name", tool.getString("name")).put("description", tool.optString("description"))
                if (claude) tools.put(f.put("input_schema", schema))
                else tools.put(JSONObject().put("type", "function").put("function", f.put("parameters", schema)))
            }
            body.put("tools", tools)
        }
        for (turn in payload.getJSONArray("contents").objects()) {
            val assistant = turn.getString("role") == "model"
            val blocks = JSONArray()
            val calls = JSONArray()
            for (part in turn.getJSONArray("parts").objects()) {
                when {
                    part.has("functionCall") -> {
                        val call = part.getJSONObject("functionCall")
                        val id = call.getString("id")
                        val name = call.getString("name")
                        val args = call.getJSONObject("args")
                        if (claude) {
                            blocks.put(JSONObject().put("type", "tool_use").put("id", id).put("name", name).put("input", args))
                        } else {
                            val fn = JSONObject().put("name", name).put("arguments", args.toString())
                            calls.put(JSONObject().put("type", "function").put("id", id).put("function", fn))
                        }
                    }
                    part.has("functionResponse") -> {
                        val result = part.getJSONObject("functionResponse")
                        val id = result.getString("id")
                        val data = result.getJSONObject("response").toString()
                        if (claude) blocks.put(JSONObject().put("type", "tool_result").put("tool_use_id", id).put("content", data))
                        else messages.put(message("tool", data).put("tool_call_id", id))
                    }
                    part.has("inline_data") -> {
                        val data = part.getJSONObject("inline_data")
                        if (data.getString("mime_type") != "image/jpeg") throw ActionFailed("Use text input for this provider")
                        if (vision) {
                            val jpeg = data.getString("data")
                            if (claude) {
                                val image = JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", jpeg)
                                blocks.put(JSONObject().put("type", "image").put("source", image))
                            } else {
                                val image = JSONObject().put("url", "data:image/jpeg;base64,$jpeg")
                                blocks.put(JSONObject().put("type", "image_url").put("image_url", image))
                            }
                        }
                    }
                    part.has("text") -> {
                        val text = part.getString("text")
                        if (text.isNotBlank()) blocks.put(JSONObject().put("type", "text").put("text", text))
                    }
                }
            }
            if (blocks.length() == 0 && calls.length() == 0) continue
            val content: Any = when {
                blocks.length() == 0 -> JSONObject.NULL
                !claude && blocks.length() == 1 && blocks.getJSONObject(0).has("text") -> blocks.getJSONObject(0).getString("text")
                else -> blocks
            }
            val msg = message(if (assistant) "assistant" else "user", content)
            if (calls.length() > 0) {
                msg.put("tool_calls", calls)
                // Some reasoning models require the previous thinking field in a tool round trip.
                turn.optString("reasoning_content").takeIf { it.isNotEmpty() }?.let { msg.put("reasoning_content", it) }
            }
            messages.put(msg)
        }
        return body
    }

    private fun JSONObject.stringField(key: String) =
        opt(key) as? String ?: throw ActionFailed("Invalid model response")

    private fun JSONObject.requireAssistantRoleIfPresent() {
        if (has("role") && opt("role") != "assistant") throw ActionFailed("Unexpected model response role")
    }

    internal fun decode(response: JSONObject, allowTools: Boolean = true): JSONObject {
        if (!response.isNull("error")) throw ActionFailed("Invalid model response")
        val parts = JSONArray()
        val result = JSONObject().put("role", "model").put("parts", parts)
        val ids = mutableSetOf<String>()
        fun call(id: String, name: String, args: JSONObject) {
            if (!allowTools || id.isBlank() || !ids.add(id) || name.isBlank()) throw ActionFailed("Invalid tool call")
            val fn = JSONObject().put("id", id).put("name", name).put("args", args)
            parts.put(JSONObject().put("functionCall", fn))
        }
        if (claude) {
            response.requireAssistantRoleIfPresent()
            if (response.optString("stop_reason") !in setOf("end_turn", "tool_use", "stop_sequence")) {
                throw ActionFailed("Incomplete model response")
            }
            for (block in response.getJSONArray("content").objects()) {
                when (block.stringField("type")) {
                    "text" -> parts.put(JSONObject().put("text", block.stringField("text")))
                    "tool_use" -> call(block.stringField("id"), block.stringField("name"), block.getJSONObject("input"))
                    "thinking" -> block.stringField("thinking")
                    "redacted_thinking" -> block.stringField("data")
                    else -> throw ActionFailed("Invalid model response")
                }
            }
            if ((response.optString("stop_reason") == "tool_use") != ids.isNotEmpty()) {
                throw ActionFailed("Tool calls disagree with stop reason")
            }
        } else {
            val choices = response.getJSONArray("choices")
            if (choices.length() != 1) throw ActionFailed("Expected one model response")
            val choice = choices.getJSONObject(0)
            if (choice.has("index") && choice.opt("index") != 0) throw ActionFailed("Unexpected model choice")
            if (choice.optString("finish_reason") !in setOf("stop", "tool_calls")) throw ActionFailed("Incomplete model response")
            val msg = choice.getJSONObject("message")
            msg.requireAssistantRoleIfPresent()
            if (!msg.isNull("refusal") && msg.stringField("refusal").isNotEmpty()) {
                throw ActionFailed("Model declined the request")
            }
            if (!msg.isNull("content")) parts.put(JSONObject().put("text", msg.stringField("content")))
            (msg.opt("reasoning_content") as? String)?.let { result.put("reasoning_content", it) }
            val calls = if (msg.isNull("tool_calls")) emptyList() else msg.getJSONArray("tool_calls").objects()
            if ((choice.optString("finish_reason") == "tool_calls") != calls.isNotEmpty()) {
                throw ActionFailed("Tool calls disagree with finish reason")
            }
            for (item in calls) {
                if (item.has("type") && item.stringField("type") != "function") throw ActionFailed("Invalid tool call")
                val fn = item.getJSONObject("function")
                call(item.stringField("id"), fn.stringField("name"), modelObject(fn.stringField("arguments")))
            }
        }
        if (parts.length() == 0) throw ActionFailed("Empty model response")
        return result
    }

    private fun message(role: String, content: Any) = JSONObject().put("role", role).put("content", content)
    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    private companion object {
        val THINKING = Regex("^claude-(opus|sonnet|haiku|fable)-5")
    }
}
