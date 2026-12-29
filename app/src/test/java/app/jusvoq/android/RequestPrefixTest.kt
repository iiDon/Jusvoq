package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. A request must repeat the one before it and add to the end, or the provider reads everything again. */
class RequestPrefixTest {
    private val server = FakeOpenAi()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val model = "gpt-6.2-sol"

    @After fun close() {
        scope.cancel()
        server.close()
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private fun act(n: Int) = FakeOpenAi.call("c$n", "act", """{"lines":["click #$n"]}""")

    private fun script(vararg items: JSONObject) {
        val left = ArrayDeque(items.toList())
        server.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.reasoning(), left.removeFirst()).toTypedArray()) }
    }

    private fun PrefixPhone.ask(words: String) = runBlocking {
        chat.ask(words)
        withTimeout(20_000) { while (chat.busy) delay(1) }
    }

    private fun bodies() = server.to(OpenAiAuth.RESPONSES).map { it.json }
    private fun JSONObject.input() = getJSONArray("input").let { a -> (0 until a.length()).map(a::getJSONObject) }
    private fun JSONObject.developers() = input().filter { it.optString("role") == "developer" }
        .map { it.getJSONArray("content").getJSONObject(0).getString("text") }

    private fun sent() = bodies().map(RenderedRequest::of)

    @Test fun everyStepReusesAllBeforeTheNewestPictureUntilTheTextIsFull() {
        script(*(1..13).map(::act).toTypedArray(), FakeOpenAi.message("Done."))
        val phone = PrefixPhone(server, model, scope)
        val page = runBlocking { phone.seen() }.length
        phone.ask("order the usual pizza")
        val sent = sent()
        assertEquals(14, sent.size)
        assertTrue("Only the newest picture is sent", sent.all { it.pictures == 1 })
        assertEquals(listOf(2) + List(13) { 3 }, sent.map { it.explicit })
        val dropped = (1 until sent.size).filter { sent[it].reuses(sent.take(it)) != sent[it - 1].marked }
        assertEquals("The old screens go once, together", 1, dropped.size)
        assertTrue("The rules are still reused then", sent[dropped[0]].reuses(sent.take(dropped[0])) > 10_000)
        for ((i, body) in bodies().withIndex()) {
            val items = body.input()
            assertEquals("The picture is in the last message, after its marker", listOf(PICTURE_MARKER, ""),
                items.last().getJSONArray("content").let { c -> (0 until c.length()).map { c.getJSONObject(it).optString("text") } })
            assertEquals("One marker for each picture", i + 1, items.count { PICTURE_MARKER in it.toString() })
            val text = body.toString()
            assertTrue("of page $i" in text)
            assertEquals("step $i", i < dropped[0], "of page 0" in text)
            assertTrue(Regex("of page \\d+").findAll(text).map { it.value }.toSet().size * page <= KEPT_TEXT)
        }
    }

    /** The provider marks the end of the last message by itself, so nothing is added for a step without a picture. */
    @Test fun stepsWithoutAPictureAreReusedToo() {
        script(act(1), act(2), act(3), FakeOpenAi.message("Done."))
        val phone = PrefixPhone(server, model, scope)
        val answer = server.responses
        server.responses = { seen, out -> phone.vision = bodies().size != 2; answer(seen, out) }
        phone.ask("order the usual pizza")
        val sent = sent()
        assertEquals("The third screenshot is missing", listOf(1, 1, 0, 1), sent.map { it.pictures })
        assertEquals(sent[1].marked, sent[2].reuses(sent.take(2)))
        assertEquals("All of it", sent[2].length, sent[3].reuses(sent.take(3)))

        val from = sent.size
        script(act(4), act(5), FakeOpenAi.message("Done."))
        PrefixPhone(server, model, scope).apply { vision = false }.ask("order the usual pizza")
        val blind = sent().drop(from)
        assertFalse(bodies().drop(from).any { PICTURE_MARKER in it.toString() })
        for (i in 1 until blind.size) assertEquals(blind[i - 1].length, blind[i].reuses(blind.take(i)))
    }

    @Test fun rulesComeFirstAndTheTimeComesOncePerUserRequestFromTheApp() {
        script(act(1), FakeOpenAi.message("Done."), FakeOpenAi.message("Again."))
        val phone = PrefixPhone(server, model, scope)
        phone.ask("open the pizza app")
        phone.ask("what time is it")
        val sent = bodies()
        val times = sent.map { body ->
            assertFalse("From GPT-6.2 on this field is never cached", body.has("instructions"))
            assertEquals("No other field", setOf("model", "store", "stream", "input", "reasoning", "tools"), body.keys().asSequence().toSet())
            assertFalse("The app's own notes stay here", listOf(APP_LINE, APPEND_ONLY, "\"$BREAKPOINT\"").any { it in body.toString() })
            val words = body.developers()
            assertEquals(2, words.size)
            assertEquals("developer", body.input().first().getString("role"))
            assertTrue(words[0].startsWith("You are Jusvoq") && "Context data only" in words[0] && "Now:" !in words[0])
            assertTrue(words[1].startsWith("Now: "))
            for (said in listOf("pizza app", "of page")) assertFalse("App words only", said in words[1])
            for (item in body.input()) if (item.optString("role") == "user") assertFalse("Now: " in item.toString())
            words[1]
        }
        assertEquals("The same time for the whole request", times[0], times[1])
        assertNotEquals("A new one for the next", times[1], times[2])
        assertEquals("The rules never change", 1, sent.map { it.developers()[0] }.toSet().size)
        val next = sent[2].input()
        val time = next.indexOfFirst { "Now: " in it.toString() }
        assertEquals("History, then the time, then the words with the screen", next.size - 3, time)
        assertTrue("open the pizza app" in next[1].toString())
        val rendered = sent()
        assertTrue("The next request reuses the rules", rendered[2].reuses(rendered.take(2)) > 10_000)
        assertFalse("of page 0" in sent[2].toString())
    }

    private val ask = Turn(JSONObject("""{"role":"user","parts":[{"text":"go"}]}"""), null, "OLD_SCREEN", pictured = true, now = "Now: 10:00")
    private val call = Turn(JSONObject("""{"role":"model","parts":[{"functionCall":{"id":"c1","name":"screen","args":{}}}]}"""), "m")
    private val result = Turn(JSONObject("""{"role":"user","parts":[{"functionResponse":{"id":"c1","name":"screen","response":{"ok":true,"screen":"NEW_SCREEN"}}}]}"""), null)

    private fun appended(jpeg: String?, last: Turn = result) =
        geminiRequest("rules", listOf(ask, call, last), Agent.toolCatalog(), jpeg, "m", true, false, append = true)

    /** An older screen may only stay beside a newer one of the same kind. */
    @Test fun nothingOldPassesForTheCurrentScreen() {
        appended("NEW_JPEG").let { body ->
            assertTrue(body.indexOf("OLD_SCREEN") in 0 until body.indexOf("NEW_SCREEN"))
            assertEquals(1, body.split("inline_data").size - 1)
        }
        assertFalse("inline_data" in appended(null))
        val found = Turn(JSONObject("""{"role":"user","parts":[{"functionResponse":{"id":"c1","name":"find","response":{"ok":true,"found":true}}}]}"""), null)
        for (jpeg in listOf("NEW_JPEG", null)) assertFalse("OLD_SCREEN" in appended(jpeg, found))
    }

    /** Private sessions and every other provider: one screen, one picture, and the time after everything that stays the same. */
    @Test fun withoutAppendingOnlyTheNewestScreenIsSent() {
        val body = JSONObject(geminiRequest("rules", listOf(ask, call, result), Agent.toolCatalog(), "NEW_JPEG", "m", true, false))
        assertFalse(listOf("OLD_SCREEN", PICTURE_MARKER, APP_LINE, APPEND_ONLY, "\"$BREAKPOINT\"").any { it in body.toString() })
        assertTrue("NEW_SCREEN" in body.toString() && "NEW_JPEG" in body.toString())
        assertEquals("rules\nNow: 10:00", ResponsesApi.encode(body, model, true).getString("instructions"))
        val quiet = Turn(ask.content, null, "S")
        assertEquals("rules", ResponsesApi.encode(JSONObject(geminiRequest("rules", listOf(quiet), JSONArray(), null, "m", true, false)), model, true)
            .getString("instructions"))
    }

    /** The answer prepared from partial words was given to one exact request. The next step must continue that one. */
    @Test fun anEarlyAnswerIsContinuedFromWhatTheModelWasSent() {
        script(act(1), FakeOpenAi.message("Done."))
        val phone = PrefixPhone(server, model, scope)
        phone.window = "window"
        phone.chat.prepare(Any(), "order the usual pizza")
        runBlocking {
            withTimeout(10_000) { while (bodies().isEmpty()) delay(1) }
            phone.chat.ask(checkNotNull(SpeechDraft { 0 }.finish("order the usual pizza.")).also { it.firstDispatch { _, _ -> } })
            withTimeout(10_000) { while (phone.chat.busy) delay(1) }
        }
        val sent = sent()
        assertEquals(2, sent.size)
        assertEquals(sent[0].marked, sent[1].reuses(sent.take(1)))
    }

    // ---- the breakpoint field ----

    private val field = "prompt_cache_breakpoint"
    private val payload = JSONObject(appended("NEW_JPEG"))

    @Test fun onlyModelsThatDocumentTheFieldGetItAndTheLayoutStaysTheSame() {
        for (id in listOf("gpt-5.6", "gpt-5.6-mini", "gpt-6-luna", "gpt-6.1-terra", "gpt-6.3-astra", "gpt-7")) assertTrue(id, ResponsesApi.breakpoints(id))
        for (id in listOf("gpt-5", "gpt-5.5", "gpt-5.5-pro", "gpt-5-2025-08-07", "gpt-4.1", "chat-latest", "gpt-x")) assertFalse(id, ResponsesApi.breakpoints(id))
        val with = ResponsesApi.encode(payload, model, true).toString()
        assertEquals(3, with.split(field).size - 1)
        assertEquals(with.replace("\"$field\":{\"mode\":\"explicit\"},", "").replace(",\"$field\":{\"mode\":\"explicit\"}", ""), ResponsesApi.encode(payload, model, true, breakpoints = false).toString())
        assertFalse(field in ResponsesApi.encode(payload, "gpt-5.5", true).toString())
        assertFalse("Other requests have none", field in ResponsesApi.encode(JSONObject(singleRequest("rules", "go", "J", "low", false)), model, true).toString())
    }

    private val searchless = mutableSetOf<String>()
    private val markless = mutableSetOf<String>()

    /** What each request carried, when the server refuses with [refuse] until that returns null. */
    private fun attempts(refuse: (marks: Boolean, search: Boolean, reasoning: Boolean) -> String?): List<String> {
        val start = server.seen.size
        fun JSONObject.has() = Triple(field in toString(), "web_search" in toString(), has("reasoning"))
        server.responses = { seen, out ->
            val (marks, search, reasoning) = seen.json.has()
            val param = refuse(marks, search, reasoning)
            if (param == null) FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("ok")).toTypedArray())
            else FakeOpenAi.reply(out, FakeOpenAi.Answer(400, JSONObject().put("error", JSONObject().put("code", "x")
                .put("param", param.ifEmpty { JSONObject.NULL })).toString()))
        }
        val plan = ChatGptPlan(object : PlanTokens {
            override suspend fun access(stale: String?) = "T"
            override fun report(problem: PlanProblem?, detail: String) = Unit
        }, true, searchless, markless) { true }
        val answer = runCatching { runBlocking { plan.complete(server.client, payload, model, search = true) } }
        check(answer.isSuccess || answer.exceptionOrNull() is PlanFailed)
        return server.seen.drop(start).map { it.json.has().let { (m, s, r) -> (if (m) "m" else "") + (if (s) "s" else "") + if (r) "r" else "" } }
    }

    @Test fun aRefusedFieldIsLeftOutOnceAndRememberedOnlyWithProof() {
        val marks = setOf(model)
        class Case(val name: String, val sent: List<String>, val again: List<String>, val refuse: (Boolean, Boolean, Boolean) -> String?)
        val name = "input[0].content[0].$field"
        for (case in listOf(
            Case("named", listOf("msr", "sr"), listOf("sr")) { m, _, _ -> if (m) name else null },
            Case("unnamed", listOf("msr", "sr"), listOf("sr")) { m, _, _ -> if (m) "" else null },
            Case("unnamed, but it was the search", listOf("msr", "sr", "r"), listOf("mr")) { _, s, _ -> if (s) "" else null },
            Case("search named", listOf("msr", "mr"), listOf("mr")) { _, s, _ -> if (s) "tools" else null },
            Case("both named", listOf("msr", "sr", "r"), listOf("r")) { m, s, _ -> if (m) name else if (s) "tools" else null },
            Case("all three", listOf("msr", "ms", "s", ""), listOf("r", "")) { m, s, r -> if (r) "reasoning.effort" else if (m) name else if (s) "tools" else null },
            Case("never accepted", listOf("msr", "sr", "r"), listOf("msr", "sr", "r")) { _, _, _ -> "" },
            Case("something else", listOf("msr"), listOf("msr")) { _, _, _ -> "input[2]" },
        )) {
            searchless.clear(); markless.clear()
            assertEquals(case.name, case.sent, attempts(case.refuse))
            assertEquals(case.name, case.again, attempts(case.refuse))
        }
        markless.clear(); searchless.clear()
        attempts { m, _, _ -> if (m) name else null }
        assertEquals(marks, markless.toSet())
        assertTrue(searchless.isEmpty())
    }

    @Test fun nothingIsRepeatedOnceTheAnswerBegan() {
        server.responses = { _, out -> FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "a"),
            JSONObject().put("type", "response.failed").put("response", JSONObject("""{"error":{"code":"x","param":"$field"}}"""))) }
        val phone = PrefixPhone(server, model, scope)
        phone.ask("order the usual pizza")
        assertEquals(1, bodies().size)
    }

    @Test fun usageIsThreeNumbers() {
        val done = FakeOpenAi.completed().apply { getJSONObject("response").put("usage", JSONObject(
            """{"input_tokens":5000,"input_tokens_details":{"cached_tokens":4200},"output_tokens":40,"note":"PRIVATE"}""")) }
        server.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("ok")).dropLast(1).toTypedArray(), done) }
        val seen = mutableListOf<String>()
        val provider = PlannerProvider("openai", Prefs.defaultEndpoint("openai"), model, true)
        runBlocking { provider.exchange(server.client, payload, "key") { }.also { assertTrue(seen.isEmpty()) } }
        runBlocking { provider.exchange(server.client, payload, "key", onUsage = { seen += it.toString() }) }
        assertEquals(listOf("input=5000 cached=4200 output=40"), seen)
        assertNull(TokenUsage.of(null))
    }
}
