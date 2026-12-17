package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Offline recovery fixtures for every provider route. Each test answers from an application interceptor,
 * so nothing reaches DNS, TLS or an account. The shared invariant: a failed, cut or repeated request
 * never makes a tool that already ran run again.
 */
class ProviderRecoveryTest {
    private class Route(val name: String, val adapter: PlannerProvider, val claude: Boolean)

    private val routes = listOf(
        Route("OpenAI", PlannerProvider("openai", "https://api.openai.com/v1", "fixture", false), false),
        Route("Kimi", PlannerProvider("openai", "https://api.moonshot.ai/v1", "fixture", false), false),
        Route("Qwen", PlannerProvider("openai", "https://fixture.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1", "fixture", false), false),
        Route("Custom HTTPS", PlannerProvider("openai", "https://fixture.invalid/v1", "fixture", false), false),
        Route("Claude", PlannerProvider("anthropic", "https://api.anthropic.com/v1", "fixture", false), true),
    )

    private val policy = AssistancePolicy(false, true, false, false)
    private val tools = policy.declarations(Agent.toolCatalog(), text = true, vision = false)
    private val ask = Turn(JSONObject("""{"role":"user","parts":[{"text":"افتح الواتساب and say hi"}]}"""), null)
    private val lines = listOf("type \"مرحبا hello\" enter", "open \"واتساب WhatsApp\"")
    private val mixedArgs = JSONObject().put("lines", JSONArray(lines)).toString()
    private val escapedArgs = """{"lines":["type \"\u0645\u0631\u062d\u0628\u0627 hello\" enter","open \"\u0648\u0627\u062a\u0633\u0627\u0628 WhatsApp\""]}"""

    // ---- local wire ----

    private class Stall(val after: Long) {
        val reached = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
    }

    private class Reply(val status: Int, val body: ByteArray, val chunk: Int, val dropAtEnd: Boolean, val stall: Stall?)

    private fun reply(status: Int, text: String, chunk: Int = 1, dropAtEnd: Boolean = false, stall: Stall? = null) =
        Reply(status, text.toByteArray(), chunk, dropAtEnd, stall)

    /** Serves scripted replies in order and records every attempt. An extra attempt gets 599. */
    private class Wire(private val replies: List<Reply>) {
        val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val calls: MutableList<Call> = Collections.synchronizedList(mutableListOf())
        val attempts get() = bodies.size

        fun client(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val sent = Buffer()
            request.body?.writeTo(sent)
            val index = synchronized(bodies) {
                val i = bodies.size
                bodies += sent.readUtf8()
                paths += request.url.encodedPath
                calls += chain.call()
                i
            }
            val r = replies.getOrElse(index) { Reply(599, "unexpected attempt".toByteArray(), 1, false, null) }
            val source = object : ForwardingSource(Buffer().write(r.body)) {
                private var delivered = 0L
                override fun read(sink: Buffer, byteCount: Long): Long {
                    r.stall?.let {
                        if (delivered >= it.after) {
                            it.reached.complete(Unit)
                            if (!it.release.await(5, TimeUnit.SECONDS)) throw IOException("fixture timeout")
                        }
                    }
                    val n = super.read(sink, minOf(byteCount, r.chunk.toLong()))
                    if (n == -1L && r.dropAtEnd) throw IOException("connection reset")
                    if (n > 0) delivered += n
                    return n
                }

                override fun close() {
                    super.close()
                    r.stall?.closed?.complete(Unit)
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(r.status).message("fixture")
                .body(source.buffer().asResponseBody()).build()
        }.build()
    }

    private fun count(text: String, part: String) = text.windowed(part.length).count { it == part }

    // ---- OpenAI-compatible and Claude bodies ----

    private class ToolUse(val id: String, val name: String, val args: String)

    /** [ToolUse.args] is raw JSON. OpenAI-compatible gateways carry it as a string. */
    private fun toolReply(route: Route, vararg calls: ToolUse): String = if (route.claude) {
        val blocks = calls.joinToString(",") {
            """{"type":"tool_use","id":"${it.id}","name":"${it.name}","input":${it.args}}"""
        }
        """{"stop_reason":"tool_use","content":[$blocks]}"""
    } else {
        val items = calls.joinToString(",") {
            """{"type":"function","id":"${it.id}","function":{"name":"${it.name}","arguments":${JSONObject.quote(it.args)}}}"""
        }
        """{"choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[$items]}}]}"""
    }

    private fun textReply(route: Route, text: String) = if (route.claude) {
        """{"stop_reason":"end_turn","content":[{"type":"text","text":${JSONObject.quote(text)}}]}"""
    } else {
        """{"choices":[{"finish_reason":"stop","message":{"content":${JSONObject.quote(text)}}}]}"""
    }

    private fun request(turns: List<Turn>) =
        JSONObject(geminiRequest("rules", turns, tools, null, "fixture", false, false))

    // Cancellation tests call the suspend forms from a coroutine. A nested runBlocking would block that thread.
    private suspend fun exchangeNow(route: Route, http: OkHttpClient, payload: JSONObject) =
        route.adapter.exchange(http, payload, "fixture")

    private fun exchange(route: Route, http: OkHttpClient, payload: JSONObject) =
        runBlocking { exchangeNow(route, http, payload) }

    private fun functionCalls(answer: JSONObject): List<JSONObject> {
        val parts = answer.getJSONArray("parts")
        return (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("functionCall") }
    }

    private fun answered(call: JSONObject) = Turn(JSONObject().put("role", "user").put("parts", JSONArray().put(
        JSONObject().put("functionResponse", JSONObject().put("name", call.getString("name"))
            .put("id", call.getString("id")).put("response", JSONObject().put("ok", true))))), null)

    @Test fun fragmentedBodiesKeepMixedLanguageToolArgumentsExact() {
        for (route in routes) for (args in listOf(mixedArgs, escapedArgs)) for (chunk in listOf(1, 2, 3, 7)) {
            val wire = Wire(listOf(reply(200, toolReply(route, ToolUse("c1", "act", args)), chunk)))
            val call = functionCalls(exchange(route, wire.client(), request(listOf(ask)))).single()
            assertEquals("c1", call.getString("id"))
            val sent = call.getJSONObject("args").getJSONArray("lines")
            val commands = (0 until sent.length()).map { Lines.parse(sent.getString(it)) }
            assertEquals(route.name, listOf("type", "open"), commands.map { it.verb })
            assertEquals(route.name, "مرحبا hello", commands[0].text)
            assertTrue(route.name, commands[0].enter)
            assertEquals(route.name, "واتساب WhatsApp", commands[1].text)
            assertEquals(1, wire.attempts)
        }
    }

    @Test fun bodyCutAtAnyByteNeverYieldsATool() {
        for (route in routes) {
            val full = toolReply(route, ToolUse("c1", "act", mixedArgs)).toByteArray()
            val wire = Wire(List(full.size) { Reply(200, full.copyOf(it), 5, false, null) })
            val http = wire.client()
            val payload = request(listOf(ask))
            for (cut in full.indices) {
                assertThrows("${route.name} cut at $cut", ActionFailed::class.java) { exchange(route, http, payload) }
            }
            // One attempt per cut: a short body is never retried or partly decoded.
            assertEquals(full.size, wire.attempts)
        }
    }

    @Test fun streamedArgumentFragmentsAreNeverRequestedOrAssembled() {
        for (route in routes) {
            val sent = Buffer()
            route.adapter.request(request(listOf(ask)), "fixture").body!!.writeTo(sent)
            assertFalse(route.name, JSONObject(sent.readUtf8()).has("stream"))
        }
        val cut = mixedArgs.indexOf("مرحبا") + 2
        val pieces = listOf(mixedArgs.take(cut), mixedArgs.drop(cut))
        for (route in routes) {
            val events = pieces.mapIndexed { i, piece ->
                if (route.claude) {
                    val delta = JSONObject().put("type", "content_block_delta").put("index", 0)
                        .put("delta", JSONObject().put("type", "input_json_delta").put("partial_json", piece))
                    "event: content_block_delta\ndata: $delta\n\n"
                } else {
                    val fn = JSONObject().put("arguments", piece)
                    if (i == 0) fn.put("name", "act")
                    val item = JSONObject().put("index", 0).put("function", fn)
                    if (i == 0) item.put("id", "c1")
                    val delta = JSONObject().put("tool_calls", JSONArray().put(item))
                    val choice = JSONObject().put("delta", delta).put("finish_reason",
                        if (i == pieces.lastIndex) "tool_calls" else JSONObject.NULL)
                    "data: ${JSONObject().put("choices", JSONArray().put(choice))}\n\n"
                }
            }
            val bodies = (1..events.size).map { events.take(it).joinToString("") } + (events.joinToString("") + "data: [DONE]\n\n")
            val wire = Wire(bodies.map { reply(200, it, 4) })
            val http = wire.client()
            for ((i, _) in bodies.withIndex()) {
                assertThrows("${route.name} stream prefix $i", ActionFailed::class.java) {
                    exchange(route, http, request(listOf(ask)))
                }
            }
            assertEquals(bodies.size, wire.attempts)
        }
    }

    @Test fun quotaAfterACompletedToolNeverReplaysItOnAnyChatRoute() {
        for (status in listOf(429, 503)) for (route in routes) {
            val executed = mutableListOf<String>()
            val wire = Wire(listOf(
                reply(200, toolReply(route, ToolUse("call-1", "act", mixedArgs)), 3),
                reply(status, "private diagnostic"),
                reply(200, textReply(route, "تم done"), 3),
            ))
            val http = wire.client()
            val first = exchange(route, http, request(listOf(ask)))
            // Chat runs each decoded call once and then hands the result to the model.
            for (call in functionCalls(first)) executed += call.getString("id")
            val history = listOf(ask, Turn(first, "fixture"), answered(functionCalls(first).single()))
            val next = request(history)
            val error = assertThrows(ActionFailed::class.java) { exchange(route, http, next) }
            assertEquals("Provider HTTP $status", error.message)
            // The user's retry sends the same turns. It must carry the call and its result once each.
            val retry = exchange(route, http, next)
            assertTrue(functionCalls(retry).isEmpty())
            assertEquals("${route.name} $status", listOf("call-1"), executed)
            assertEquals(3, wire.attempts)
            assertEquals(wire.bodies[1], wire.bodies[2])
            assertEquals(2, count(wire.bodies[2], "call-1"))
            assertFalse("call-1" in wire.bodies[0])
        }
    }

    @Test fun cancellingMidBodyAfterPartialToolArgumentsRunsNothingAndDoesNotRetry() = runBlocking {
        for (route in routes) {
            val full = toolReply(route, ToolUse("c1", "act", mixedArgs))
            val stall = Stall(after = (full.length / 2).toLong())
            val wire = Wire(listOf(reply(200, full, 4, stall = stall), reply(200, full)))
            val executed = mutableListOf<String>()
            val job = launch {
                val answer = exchangeNow(route, wire.client(), request(listOf(ask)))
                for (call in functionCalls(answer)) executed += call.getString("id")
            }
            try {
                withTimeout(5000) { stall.reached.await() }
                job.cancel()
                withTimeout(5000) { while (!wire.calls.single().isCanceled()) delay(10) }
            } finally {
                stall.release.countDown()
            }
            withTimeout(5000) { job.join() }
            withTimeout(5000) { stall.closed.await() }
            assertTrue(job.isCancelled)
            delay(50)
            assertEquals(route.name, emptyList<String>(), executed)
            assertEquals(route.name, 1, wire.attempts)
        }
    }

    @Test fun missingVisionDropsImagesWithoutLeavingEmptyMessages() {
        val payload = JSONObject("""{"systemInstruction":{"parts":[{"text":"rules"}]},"contents":[
            {"role":"user","parts":[{"text":"مرحبا"}]},
            {"role":"model","parts":[{"functionCall":{"id":"c1","name":"screen","args":{}}}]},
            {"role":"user","parts":[{"functionResponse":{"id":"c1","name":"screen","response":{"ok":true}}},
              {"inline_data":{"mime_type":"image/jpeg","data":"IMG"}}]},
            {"role":"user","parts":[{"inline_data":{"mime_type":"image/jpeg","data":"IMG"}}]}]}""")
        for (route in routes) {
            val provider = { vision: Boolean ->
                PlannerProvider(if (route.claude) "anthropic" else "openai",
                    if (route.claude) "https://api.anthropic.com/v1" else "https://fixture.invalid/v1", "fixture", vision)
            }
            val blind = provider(false).encode(payload)
            assertFalse(route.name, "IMG" in blind.toString())
            val messages = blind.getJSONArray("messages")
            for (i in 0 until messages.length()) {
                val message = messages.getJSONObject(i)
                val content = message.opt("content")
                val empty = content == JSONObject.NULL || (content is JSONArray && content.length() == 0)
                assertTrue("${route.name} message $i is empty", !empty || message.has("tool_calls"))
            }
            assertEquals(route.name, 2, count(blind.toString(), "\"c1\""))
            assertTrue(route.name, "IMG" in provider(true).encode(payload).toString())
        }
        val body = geminiRequest("rules", listOf(ask), tools, "IMG", "fixture", false, false)
        assertFalse("IMG" in body || "inline_data" in body || "[picture" in body)
    }

    private fun portable(schema: JSONObject, where: String) {
        assertTrue("$where type", schema.optString("type") in setOf("object", "array", "string", "number", "integer", "boolean"))
        val props = schema.optJSONObject("properties")
        for (key in schema.optJSONArray("required")?.let { r -> (0 until r.length()).map(r::getString) }.orEmpty()) {
            assertTrue("$where requires missing $key", props?.has(key) == true)
        }
        if (props != null) for (key in props.keys()) portable(props.getJSONObject(key), "$where.$key")
        if (schema.optString("type") == "array") portable(schema.getJSONObject("items"), "$where[]")
    }

    @Test fun everyOfferedToolConvertsToAPortableSchema() {
        val catalog = Agent.toolCatalog()
        val offered = mutableListOf(ReadOnlyTools.declarations(catalog))
        for (guide in listOf(false, true)) for (drawing in listOf(false, true)) for (silent in listOf(false, true)) {
            for (text in listOf(false, true)) for (vision in listOf(false, true)) {
                offered += AssistancePolicy(guide, drawing, silent, remember = !guide).declarations(catalog, text, vision)
            }
        }
        for (declarations in offered) {
            val payload = JSONObject(geminiRequest("rules", listOf(ask), declarations, null, "fixture", false, false))
            val names = (0 until declarations.length()).map { declarations.getJSONObject(it).getString("name") }
            for (route in routes) {
                val wire = route.adapter.encode(payload).optJSONArray("tools") ?: JSONArray()
                assertEquals(names.size, wire.length())
                for (i in names.indices) {
                    val entry = wire.getJSONObject(i)
                    val tool = if (route.claude) entry else entry.getJSONObject("function")
                    assertEquals(if (route.claude) setOf("name", "description", "input_schema")
                        else setOf("name", "description", "parameters"), tool.keys().asSequence().toSet())
                    if (!route.claude) assertEquals(setOf("type", "function"), entry.keys().asSequence().toSet())
                    assertEquals(names[i], tool.getString("name"))
                    val schema = tool.getJSONObject(if (route.claude) "input_schema" else "parameters")
                    assertEquals("object", schema.getString("type"))
                    portable(schema, "${route.name}.${names[i]}")
                }
            }
        }
    }

    @Test fun callsOutsideTheOfferedToolsOrWithUnusableArgumentsRunNothing() {
        val scope = ToolScope(tools)
        for (route in routes) {
            val adapter = route.adapter
            val outside = adapter.decodeBody(toolReply(route, ToolUse("a", "screen", "{}"), ToolUse("b", "delete_everything", "{}")), true)
            assertEquals(2, functionCalls(outside).size)
            assertFalse(route.name, scope.accepts(functionCalls(outside)))
            val offered = adapter.decodeBody(toolReply(route, ToolUse("a", "screen", "{}"), ToolUse("b", "act", mixedArgs)), true)
            assertTrue(route.name, scope.accepts(functionCalls(offered)))
            // A text-only planner never owns tools.
            assertThrows(ActionFailed::class.java) { adapter.decodeBody(toolReply(route, ToolUse("a", "screen", "{}")), false) }
            for (bad in listOf("[]", "null", "42", "\"x\"", "", """{"lines":["a"]""")) {
                assertThrows("${route.name} args <$bad>", ActionFailed::class.java) {
                    adapter.decodeBody(toolReply(route, ToolUse("a", "screen", "{}"), ToolUse("b", "act", bad)), true)
                }
            }
            assertThrows(ActionFailed::class.java) {
                adapter.decodeBody(toolReply(route, ToolUse("a", "screen", "{}"), ToolUse("a", "act", mixedArgs)), true)
            }
        }
    }

    // ---- Gemini chat: one buffered request per attempt ----

    private suspend fun geminiChatNow(http: OkHttpClient, body: String, model: String) =
        geminiOnce(http, Request.Builder().url("https://fixture.invalid/$model").post(body.toRequestBody("application/json".toMediaType())).build(), model)

    private fun geminiChat(http: OkHttpClient, body: String, model: String) = runBlocking { geminiChatNow(http, body, model) }

    private fun geminiTool(id: String, args: String) =
        """{"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[{"functionCall":{"id":"$id","name":"act","args":$args}}]}}]}"""

    @Test fun geminiChatQuotaRetryNeverReplaysACompletedTool() {
        for (status in listOf(429, 503)) {
            val executed = mutableListOf<String>()
            val wire = Wire(listOf(
                reply(200, geminiTool("g1", mixedArgs), 1),
                reply(status, "busy"),
                reply(200, """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"تم done"}]}}]}""", 1),
            ))
            val http = wire.client()
            val first = geminiChat(http, geminiRequest("rules", listOf(ask), tools, null, "primary", false, false), "primary")
            val call = first.getJSONArray("parts").getJSONObject(0).getJSONObject("functionCall")
            assertEquals(lines, (0 until 2).map { call.getJSONObject("args").getJSONArray("lines").getString(it) })
            executed += call.getString("id")
            val history = listOf(ask, Turn(first.put("role", "model"), "primary"), answered(call))
            val next = geminiRequest("rules", history, tools, null, "primary", false, false)
            val busy = assertThrows(GeminiBusy::class.java) { geminiChat(http, next, "primary") }
            assertEquals(status == 429, busy.limit)
            // Brain.chat asks the other model with the same turns.
            val retry = geminiChat(http, geminiRequest("rules", history, tools, null, "fallback", false, false), "fallback")
            assertNull(retry.getJSONArray("parts").getJSONObject(0).optJSONObject("functionCall"))
            assertEquals(listOf("g1"), executed)
            assertEquals(3, wire.attempts)
            assertEquals(wire.bodies[1], wire.bodies[2])
            assertEquals(2, count(wire.bodies[2], "\"id\":\"g1\""))
        }
    }

    @Test fun geminiChatCutBodyNeverYieldsATool() {
        val full = geminiTool("g1", mixedArgs).toByteArray()
        val wire = Wire(List(full.size) { Reply(200, full.copyOf(it), 5, false, null) })
        val http = wire.client()
        for (cut in full.indices) {
            val error = runCatching { geminiChat(http, "{}", "primary") }.exceptionOrNull()
            assertTrue("cut at $cut: $error", error is ActionFailed || error is GeminiBusy)
        }
        assertEquals(full.size, wire.attempts)
    }

    @Test fun cancellingGeminiChatMidBodyRunsNothingAndDoesNotRetry() = runBlocking {
        val full = geminiTool("g1", mixedArgs)
        val stall = Stall(after = (full.length / 2).toLong())
        val wire = Wire(listOf(reply(200, full, 4, stall = stall), reply(200, full)))
        val executed = mutableListOf<String>()
        val job = launch {
            val answer = geminiChatNow(wire.client(), "{}", "primary")
            executed += answer.toString()
        }
        try {
            withTimeout(5000) { stall.reached.await() }
            job.cancel()
            withTimeout(5000) { while (!wire.calls.single().isCanceled()) delay(10) }
        } finally {
            stall.release.countDown()
        }
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
        assertTrue(executed.isEmpty())
        assertEquals(1, wire.attempts)
    }

    // ---- Gemini streaming planner ----

    private fun event(text: String, finish: Boolean = false): String {
        val candidate = JSONObject().put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))
        if (finish) candidate.put("finishReason", "STOP")
        return "data: ${JSONObject().put("candidates", JSONArray().put(candidate))}\n\n"
    }

    // Splits a command inside Arabic text and between two lines.
    private val streamed = event("type \"مر") + event("حبا hello\" enter\nscroll ") + event("down\n", finish = true)
    private val firstLine = "type:مرحبا hello"

    private suspend fun planNow(wire: Wire, completed: MutableList<String>) {
        val commands = PlannerLines {
            val command = Lines.parse(it)
            completed += "${command.verb}:${command.text}"
        }
        geminiStream(wire.client(), "primary", "fallback", { Request.Builder().url("https://fixture.invalid/$it").build() },
            commands::append)
        commands.finish()
    }

    private fun plan(wire: Wire, completed: MutableList<String>) = runBlocking { planNow(wire, completed) }

    @Test fun busyPrimaryBeforeOutputRetriesOnceAndRunsEachCommandOnce() {
        for (status in listOf(429, 500, 502, 503, 504)) {
            val completed = mutableListOf<String>()
            val wire = Wire(listOf(reply(status, "busy"), reply(200, streamed, 1)))
            plan(wire, completed)
            assertEquals(listOf("/primary", "/fallback"), wire.paths)
            assertEquals("$status", listOf(firstLine, "scroll:down"), completed)
        }
    }

    @Test fun bothModelsBusyRunsNothing() {
        val completed = mutableListOf<String>()
        val wire = Wire(listOf(reply(503, "busy"), reply(429, "limit"), reply(200, streamed)))
        val error = assertThrows(ActionFailed::class.java) { plan(wire, completed) }
        assertEquals("model fallback answered HTTP 429", error.message)
        assertEquals(listOf("/primary", "/fallback"), wire.paths)
        assertTrue(completed.isEmpty())
    }

    @Test fun lostConnectionAfterACompletedCommandNeverRestartsOnTheFallback() {
        val completed = mutableListOf<String>()
        val wire = Wire(listOf(reply(200, event("type \"مر") + event("حبا hello\" enter\nscroll "), 1, dropAtEnd = true),
            reply(200, streamed)))
        assertThrows(ActionFailed::class.java) { plan(wire, completed) }
        assertEquals(listOf("/primary"), wire.paths)
        assertEquals(listOf(firstLine), completed)
    }

    @Test fun inBandOverloadAfterACompletedCommandNeverRestarts() {
        for ((code, status) in listOf(429 to "RESOURCE_EXHAUSTED", 500 to "INTERNAL", 503 to "UNAVAILABLE")) {
            val completed = mutableListOf<String>()
            val error = """data: {"error":{"code":$code,"status":"$status"}}""" + "\n\n"
            val wire = Wire(listOf(reply(200, event("type \"مر") + event("حبا hello\" enter\nscroll ") + error, 1), reply(200, streamed)))
            assertThrows(ActionFailed::class.java) { plan(wire, completed) }
            assertEquals(listOf("/primary"), wire.paths)
            assertEquals(listOf(firstLine), completed)
        }
    }

    @Test fun cancellingMidStreamStopsCommandsAndSkipsTheFallback() = runBlocking {
        val completed = mutableListOf<String>()
        val partial = event("type \"مر") + event("حبا hello\" enter\nscroll ")
        val stall = Stall(after = partial.toByteArray().size.toLong())
        val wire = Wire(listOf(reply(200, partial + event("down\n", finish = true), 1, stall = stall), reply(200, streamed)))
        val job = launch { planNow(wire, completed) }
        try {
            withTimeout(5000) { stall.reached.await() }
            job.cancel()
            withTimeout(5000) { while (!wire.calls.single().isCanceled()) delay(10) }
        } finally {
            stall.release.countDown()
        }
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
        assertEquals(listOf(firstLine), completed)
        assertEquals(listOf("/primary"), wire.paths)
    }

    // ---- Gemini Live ----

    @Test fun liveReconnectCannotReplayCompletedOrCancelledIds() {
        // Mirrors CallService.handle: cancelled IDs are claimed first, then each unseen call ID runs once.
        // The ID set belongs to the call, so a replacement socket shares it.
        val ids = LiveRequestIds()
        val ran = mutableListOf<String>()
        fun deliver(frame: String) {
            val message = LiveProtocol.parse(frame)
            message.cancelled.forEach { ids.claim(it, priority = true) }
            for (call in message.calls.distinctBy { it.id }) {
                if (call.id in message.cancelled) continue
                if (ids.claim(call.id)) ran += call.id
            }
        }
        fun frame(id: String, extra: String = "") =
            """{"toolCall":{"functionCalls":[{"id":"$id","name":"act","args":$mixedArgs}]}$extra}"""
        val first = LiveProtocol.parse(frame("a")).calls.single()
        assertEquals(lines, (0 until 2).map { first.args.getJSONArray("lines").getString(it) })
        deliver(frame("a"))
        deliver("""{"toolCallCancellation":{"ids":["b"]}}""")
        deliver(frame("b"))
        // The socket is replaced and the server resends both calls.
        deliver(frame("a"))
        deliver(frame("b"))
        // A frame that also reports quota, shutdown or interruption starts nothing.
        deliver(frame("c", ""","error":{"code":429,"status":"RESOURCE_EXHAUSTED"}"""))
        deliver(frame("c", ""","error":{"code":503,"status":"UNAVAILABLE"}"""))
        deliver(frame("c", ""","goAway":{}"""))
        assertEquals(listOf("a"), ran)
        // The suppressed frames never claimed the ID, so one clean frame still runs it exactly once.
        deliver(frame("c"))
        deliver(frame("c"))
        assertEquals(listOf("a", "c"), ran)
    }

    @Test fun plannerFailureAfterCompletedCommandsNamesThemForTheLiveModel() {
        val quota = ActionFailed("model fallback answered HTTP 429")
        assertSame(quota, plannerStopped(quota, emptyList()))
        val receipts = listOf("old", "فتح الإعدادات", "typed \"مرحبا hello\"", "scrolled down", "clicked #3")
        val note = checkNotNull(plannerStopped(quota, receipts).message)
        assertTrue(note.startsWith("model fallback answered HTTP 429."))
        assertTrue("do not repeat" in note)
        assertTrue("typed \"مرحبا hello\"" in note && "clicked #3" in note)
        assertFalse("old" in note.substringAfter("check the screen"))
        // The live model sees only the first 400 characters of the note.
        val long = List(8) { "ن".repeat(200) }
        assertTrue(plannerStopped(quota, long).message!!.length <= 400)
    }
}
