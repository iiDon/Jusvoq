package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ResponsesApiTest {
    private val openAi = FakeOpenAi()
    @After fun close() = openAi.close()

    private class Tokens : PlanTokens {
        val asked = CopyOnWriteArrayList<String?>()
        val reports = CopyOnWriteArrayList<PlanProblem?>()
        var fail: PlanProblem? = null
        override suspend fun access(stale: String?): String {
            asked += stale
            fail?.let { throw PlanFailed(it) }
            return if (stale == null) "TOKEN_1" else "TOKEN_2"
        }
        override fun report(problem: PlanProblem?, detail: String) { reports += problem }
    }

    private val tokens = Tokens()
    private fun plan(vision: Boolean = true) = ChatGptPlan(tokens, vision) { true }
    private val model = "gpt-6.1-terra"
    private val planner = JSONObject("""{"systemInstruction":{"parts":[{"text":"rules"}]},"contents":[{"role":"user","parts":[{"text":"go"}]}]}""")
    private val ask = Turn(JSONObject("""{"role":"user","parts":[{"text":"افتح الواتساب"}]}"""), null, "[the screen now]\nA")
    private fun chat(vararg turns: Turn, jpeg: String? = "JPEG", deep: Boolean = false) =
        JSONObject(geminiRequest("rules", turns.toList(), Agent.toolCatalog(), jpeg, model, true, deep))
    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
    private fun answer(vararg events: JSONObject) { openAi.responses = { _, out -> FakeOpenAi.sse(out, *events) } }
    private fun send(payload: JSONObject = chat(ask), onText: (String) -> Unit = {}) =
        runBlocking { plan().complete(openAi.client, payload, model, onText = onText) }

    @Test fun requestUsesOnlySupportedFieldsAndGroupsToolsInANamespace() {
        val body = ResponsesApi.encode(chat(ask), model, vision = true)
        assertEquals(setOf("model", "store", "stream", "instructions", "input", "reasoning", "tools"), body.keys().asSequence().toSet())
        assertEquals(false, body.get("store"))
        assertEquals(true, body.get("stream"))
        assertEquals("rules", body.getString("instructions"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        val group = body.getJSONArray("tools").objects().single()
        assertEquals("namespace", group.getString("type"))
        val names = group.getJSONArray("tools").objects().onEach {
            assertEquals("function", it.getString("type"))
            assertEquals("object", it.getJSONObject("parameters").getString("type"))
            assertEquals(false, it.get("strict"))
        }.map { it.getString("name") }
        assertEquals(Agent.toolCatalog().objects().map { it.getString("name") }, names)
        val message = body.getJSONArray("input").objects().single()
        assertEquals(listOf("input_text", "input_text", "input_text", "input_image"), message.getJSONArray("content").objects().map { it.getString("type") })
        assertTrue(message.toString().replace("\\/", "/").contains("data:image/jpeg;base64,JPEG"))

        assertFalse("JPEG" in ResponsesApi.encode(chat(ask), model, vision = false).toString())
        assertEquals("medium", ResponsesApi.encode(chat(ask, deep = true), model, true).getJSONObject("reasoning").getString("effort"))
        assertFalse(ResponsesApi.encode(planner, model, true).has("tools"))
        for (other in listOf("gpt-4.1", "gpt-5.2-pro", "chat-latest", "someday")) assertFalse(other, ResponsesApi.encode(planner, other, true).has("reasoning"))
    }

    @Test fun toolRoundTripReplaysReasoningCallAndResultInOrder() {
        answer(*FakeOpenAi.stream(FakeOpenAi.reasoning().put("surprise", 1), FakeOpenAi.message("On it", "commentary"),
            FakeOpenAi.call("c1", "act", """{"lines":["open \"واتساب\""]}""")).toTypedArray())
        val reply = send()
        val call = reply.getJSONArray("parts").objects().mapNotNull { it.optJSONObject("functionCall") }.single()
        assertEquals("open \"واتساب\"", call.getJSONObject("args").getJSONArray("lines").getString(0))

        val result = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse",
            JSONObject().put("id", "c1").put("name", "act").put("response", JSONObject().put("ok", true).put("screen", "NEW")))))
        val input = ResponsesApi.encode(chat(ask, Turn(reply, model), Turn(result, null)), model, true).getJSONArray("input").objects()
        assertEquals(listOf("message", "reasoning", "message", "function_call", "function_call_output", "message"), input.map { it.getString("type") })
        assertEquals("OPAQUE", input[1].getString("encrypted_content"))
        assertFalse(input[1].has("surprise"))
        assertEquals("commentary", input[2].getString("phase"))
        assertEquals("phone", input[3].getString("namespace"))
        assertEquals("c1", input[4].getString("call_id"))
        assertTrue("NEW" in input[4].getString("output"))
        assertTrue(input.none { it.optString("role") == "system" })
        // Old answers from the conversation log have no raw items.
        val old = Turn(JSONObject("""{"role":"model","parts":[{"text":"earlier"}]}"""), null)
        assertEquals("earlier", ResponsesApi.encode(chat(ask, old, ask), model, true).getJSONArray("input").getJSONObject(1).getString("content"))
    }

    @Test fun commandsArriveWhileTheModelIsStillWriting() {
        val lines = CopyOnWriteArrayList<String>()
        val first = CountDownLatch(1)
        var early = false
        val commands = PlannerLines { lines += it; first.countDown() }
        openAi.responses = { _, out ->
            FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "tap #"), FakeOpenAi.delta(0, "4\nscroll "))
            // The rest is written only after the first command reached the app.
            early = first.await(5, TimeUnit.SECONDS)
            for (event in listOf(FakeOpenAi.delta(0, "down"), FakeOpenAi.done(0, FakeOpenAi.message("tap #4\nscroll down")), FakeOpenAi.completed())) FakeOpenAi.event(out, event)
        }
        send(planner, commands::append)
        assertTrue(early)
        assertEquals(listOf("tap #4"), lines.toList())
        commands.finish()
        assertEquals(listOf("tap #4", "scroll down"), lines.toList())
        assertEquals(listOf<PlanProblem?>(null), tokens.reports.toList())
    }

    @Test fun twoMessagesNeverJoinIntoOneCommand() {
        val text = StringBuilder()
        answer(*FakeOpenAi.stream(FakeOpenAi.message("tap #4"), FakeOpenAi.message("scroll down")).toTypedArray())
        send(planner) { text.append(it) }
        assertEquals("tap #4\nscroll down", text.toString())
        answer(*FakeOpenAi.stream(FakeOpenAi.message("Looking", "commentary"), FakeOpenAi.message("Done", "final_answer")).toTypedArray())
        assertEquals("Done", send().getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test fun aStreamCutAfterAnyEventReleasesNoToolAndIsNotRepeated() {
        val events = FakeOpenAi.stream(FakeOpenAi.message("ok"), FakeOpenAi.call("c1", "act", """{"lines":["back"]}"""))
        for (kept in 0 until events.size) {
            answer(*events.take(kept).toTypedArray())
            assertEquals("Incomplete model response", assertThrows(ActionFailed::class.java) { send() }.message)
        }
        assertEquals(events.size, openAi.to(OpenAiAuth.RESPONSES).size)
        // Half an event is not an event.
        val whole = "data: ${events.last()}\n\n"
        openAi.responses = { _, out ->
            FakeOpenAi.sse(out, *events.dropLast(1).toTypedArray())
            out.write(whole.dropLast(1).toByteArray())
        }
        assertThrows(ActionFailed::class.java) { send() }
    }

    @Test fun invalidResponsesAreRejectedWhole() {
        fun call(id: String = "c1", name: String = "act", args: String = "{}") = FakeOpenAi.call(id, name, args)
        val bad = mapOf(
            "duplicate id" to FakeOpenAi.stream(call(), call()), "blank id" to FakeOpenAi.stream(call(id = " ")),
            "blank name" to FakeOpenAi.stream(call(name = "")), "array arguments" to FakeOpenAi.stream(call(args = "[]")),
            "cut arguments" to FakeOpenAi.stream(call(args = "{\"lines\":[")), "trailing arguments" to FakeOpenAi.stream(call(args = "{} {}")),
            "other namespace" to FakeOpenAi.stream(call().put("namespace", "shell")), "unfinished call" to FakeOpenAi.stream(call().put("status", "incomplete")),
            "hosted tool" to FakeOpenAi.stream(JSONObject().put("type", "web_search_call")), "empty" to FakeOpenAi.stream(),
            "other speaker" to FakeOpenAi.stream(FakeOpenAi.message("hi").put("role", "user")),
            "changed text" to listOf(FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "a"), FakeOpenAi.done(0, FakeOpenAi.message("b")), FakeOpenAi.completed()),
            "interleaved messages" to listOf(FakeOpenAi.added(0, "message"), FakeOpenAi.added(1, "message"), FakeOpenAi.delta(0, "tap #1"), FakeOpenAi.delta(1, "2"),
                FakeOpenAi.done(0, FakeOpenAi.message("tap #1")), FakeOpenAi.done(1, FakeOpenAi.message("2")), FakeOpenAi.completed()),
            "open item" to listOf(FakeOpenAi.added(0, "function_call"), FakeOpenAi.completed()),
            "other calls at the end" to FakeOpenAi.stream(call()).dropLast(1) + FakeOpenAi.completed(call("c2")),
            "refusal" to listOf(FakeOpenAi.added(0, "message"), JSONObject().put("type", "response.refusal.delta").put("delta", "no")),
            "incomplete" to FakeOpenAi.stream(call()).dropLast(1) + JSONObject().put("type", "response.incomplete").put("response", JSONObject()),
            "failed status" to listOf(FakeOpenAi.completed().apply { getJSONObject("response").put("status", "failed") }),
        )
        for ((name, events) in bad) {
            answer(*events.toTypedArray())
            assertThrows(name, ActionFailed::class.java) { send() }
        }
        assertEquals("No repeats", bad.size, openAi.to(OpenAiAuth.RESPONSES).size)
        // The planner offers no tools, so any call there is refused.
        answer(*FakeOpenAi.stream(call()).toTypedArray())
        assertThrows(ActionFailed::class.java) { send(planner) }
    }

    @Test fun refusalsBecomeClearProblemsWithoutTheServersWords() {
        fun error(code: String, param: String? = null) =
            JSONObject().put("error", JSONObject().put("code", code).put("param", param ?: JSONObject.NULL).put("message", "PRIVATE words")).toString()
        val cases = listOf(
            Triple(429, error("subscription_sharing_usage_limit_exceeded"), PlanProblem.UsageLimit),
            Triple(403, error("subscription_sharing_user_not_eligible"), PlanProblem.NotEligible),
            Triple(503, error("subscription_sharing_usage_unavailable"), PlanProblem.Busy),
            Triple(400, error("subscription_sharing_unsupported_capability", "model"), PlanProblem.Model),
            Triple(400, error("subscription_sharing_unsupported_capability", "tools"), PlanProblem.Rejected),
            Triple(403, error("chatpass_v2_scope_not_authorized"), PlanProblem.NotPermitted),
            Triple(403, """{"detail":"PRIVATE region"}""", PlanProblem.NotPermitted),
            Triple(503, "PRIVATE", PlanProblem.Busy), Triple(307, "", PlanProblem.Rejected),
        )
        for ((status, body, problem) in cases) {
            val before = openAi.seen.size
            openAi.responses = { _, out -> FakeOpenAi.reply(out, FakeOpenAi.Answer(status, body)) }
            val failure = assertThrows(PlanFailed::class.java) { send() }
            assertEquals("$status $body", problem, failure.problem)
            assertEquals(problem.said.en, failure.message)
            assertEquals(problem, tokens.reports.last())
            assertTrue("HTTP $status" in failure.detail && "req_1" in failure.detail)
            assertFalse("PRIVATE" in failure.detail + failure.message || "TOKEN" in failure.detail)
            assertEquals("Sent once, no redirect", before + 1, openAi.seen.size)
        }
        // A limit can also arrive after the answer began.
        val text = StringBuilder()
        answer(FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "back\n"), JSONObject().put("type", "response.failed").put("response",
            JSONObject("""{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"PRIVATE"}}""")))
        assertEquals(PlanProblem.UsageLimit, assertThrows(PlanFailed::class.java) { send(planner) { text.append(it) } }.problem)
        assertEquals("back\n", text.toString())

        tokens.fail = PlanProblem.SignInAgain
        val before = openAi.seen.size
        assertEquals(PlanProblem.SignInAgain, assertThrows(PlanFailed::class.java) { send() }.problem)
        assertEquals(before, openAi.seen.size)
    }

    @Test fun aRefusedTokenIsRenewedOnceAndARefusedReasoningSettingIsDropped() {
        openAi.responses = { seen, out ->
            if (seen.authorization == "Bearer TOKEN_1") FakeOpenAi.reply(out, FakeOpenAi.Answer(401, "{}"))
            else FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("ok")).toTypedArray())
        }
        assertEquals("ok", send().getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals(listOf(null, "TOKEN_1"), tokens.asked.toList())
        openAi.responses = { _, out -> FakeOpenAi.reply(out, FakeOpenAi.Answer(401, "{}")) }
        val before = openAi.seen.size
        assertEquals(PlanProblem.SignInAgain, assertThrows(PlanFailed::class.java) { send() }.problem)
        assertEquals(before + 2, openAi.seen.size)

        openAi.responses = { seen, out ->
            if (seen.json.has("reasoning")) FakeOpenAi.reply(out, FakeOpenAi.Answer(400, """{"error":{"code":"unsupported_value","param":"reasoning.effort"}}"""))
            else FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("ok")).toTypedArray())
        }
        val plan = plan()
        val start = openAi.seen.size
        repeat(2) { runBlocking { plan.complete(openAi.client, chat(ask), model) } }
        assertEquals("Remembered for the next request", start + 3, openAi.seen.size)
    }

    @Test fun thePrivateWindowIsCheckedAfterTheTokenAndBeforeEverySend() {
        val order = mutableListOf<String>()
        val slow = object : PlanTokens {
            override suspend fun access(stale: String?): String { order += "token"; return "T" }
            override fun report(problem: PlanProblem?, detail: String) = Unit
        }
        assertThrows(ActionFailed::class.java) {
            runBlocking { ChatGptPlan(slow, true) { true }.complete(openAi.client, chat(ask), model, { order += "check"; throw ActionFailed("Private screen changed") }) }
        }
        assertEquals(listOf("token", "check"), order)
        assertTrue(openAi.seen.isEmpty())
    }

    @Test fun cancellingStopsTheRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        openAi.responses = { _, out ->
            FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"))
            started.complete(Unit)
            try { while (true) { FakeOpenAi.event(out, FakeOpenAi.delta(0, "x")); Thread.sleep(5) } } catch (_: java.io.IOException) { closed.complete(Unit) }
        }
        val job = launch(Dispatchers.IO) { plan().complete(openAi.client, planner, model) }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()
        withTimeout(5_000) { closed.await() }
        assertEquals(1, openAi.seen.size)
    }

    @Test fun apiKeyRouteUsesResponsesOnlyForOpenAisOwnGpt6Models() {
        fun sent(base: String, id: String, provider: String = "openai", deep: Boolean = false): Pair<String, JSONObject> {
            val request = PlannerProvider(provider, base, id, false).request(chat(ask, deep = deep), "key")
            return request.url.toString() to JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        }
        val official = Prefs.defaultEndpoint("openai")
        for (option in ProviderPreset.OpenAI.choices(ModelRole.Planner)) assertEquals("$official/responses", sent(official, option.id).first)
        assertEquals("$official/chat/completions", sent(official, "gpt-4.1-mini").first)
        assertEquals("https://other.example/v1/chat/completions", sent("https://other.example/v1", "gpt-6.1-terra").first)
        assertEquals(ResponsesApi.encode(chat(ask), "gpt-6-luna", false).toString(), sent(official, "gpt-6-luna").second.toString())

        val text = StringBuilder()
        answer(*FakeOpenAi.stream(FakeOpenAi.message("back")).toTypedArray())
        runBlocking { PlannerProvider("openai", official, "gpt-6-luna", false).exchange(openAi.client, planner, "key") { text.append(it) } }
        assertEquals("back", text.toString())

        val claude = Prefs.defaultEndpoint("anthropic")
        for (option in ProviderPreset.Claude.choices(ModelRole.Planner)) {
            val body = sent(claude, option.id, "anthropic").second
            assertEquals("low", body.getJSONObject("output_config").getString("effort"))
            assertEquals(MAX_OUTPUT_TOKENS, body.getInt("max_tokens"))
        }
        assertEquals("medium", sent(claude, "claude-sonnet-5-6", "anthropic", deep = true).second.getJSONObject("output_config").getString("effort"))
        val saved = sent(claude, "claude-sonnet-4-6", "anthropic").second
        assertFalse(saved.has("output_config"))
        assertEquals(4096, saved.getInt("max_tokens"))
    }
}
