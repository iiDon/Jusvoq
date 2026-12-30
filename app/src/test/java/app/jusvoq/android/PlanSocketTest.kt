package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/** Issue #75. One open connection for a chat on the plan, against a local server. OpenAI's own behavior is not proven here. */
class PlanSocketTest {
    private val openAi = FakeOpenAi()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = AtomicLong()
    private val route = SocketRoute()
    private val model = "gpt-6.1-terra"
    private val reports = CopyOnWriteArrayList<PlanProblem?>()
    @Volatile private var token = "SECRET_TOKEN_1"
    @Volatile private var signedOut = false
    private val tokens = object : PlanTokens {
        override suspend fun access(stale: String?): String {
            if (signedOut) throw PlanFailed(PlanProblem.SignInAgain)
            if (stale == token) token = "SECRET_TOKEN_2"
            return token
        }
        override fun report(problem: PlanProblem?, detail: String) { reports += problem }
    }
    private val plan = ChatGptPlan(tokens, true, mutableSetOf(), mutableSetOf(), mutableSetOf()) { true }

    /** Every request that came over a WebSocket, and what the server does with each. The last one repeats. */
    private val got = CopyOnWriteArrayList<JSONObject>()
    private val script = java.util.concurrent.ConcurrentLinkedDeque<(FakeOpenAi.Peer, JSONObject) -> Boolean>()
    private var ids = 0

    @Before fun start() {
        Call.access = SessionAccess()
        Call.update { CallState() }
        openAi.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("over http")).toTypedArray()) }
        openAi.socket = { peer ->
            while (true) {
                val event = peer.next() ?: break
                got += event
                val step = if (script.isEmpty()) ::answer else script.poll()!!
                if (!step(peer, event)) break
            }
        }
    }

    @After fun stop() {
        scope.cancel()
        openAi.close()
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private fun answer(peer: FakeOpenAi.Peer, event: JSONObject): Boolean = act(peer, "c${++ids}")
    private fun act(peer: FakeOpenAi.Peer, id: String): Boolean {
        peer.send(*FakeOpenAi.stream("resp_$id", FakeOpenAi.reasoning(), FakeOpenAi.call(id, "act", """{"lines":["click #3"]}""")).toTypedArray())
        return true
    }
    private fun say(vararg events: JSONObject): (FakeOpenAi.Peer, JSONObject) -> Boolean = { peer, _ -> peer.send(*events); true }

    private fun until(what: String, done: () -> Boolean) = runBlocking {
        withTimeout(10_000) { while (!done()) delay(2) }
        assertTrue(what, done())
    }

    private fun opened(first: Long = 5_000, silence: Long = 5_000) = PlanSocket(openAi.client, tokens, scope, route, now::get, first, silence).also {
        it.open()
        until("open") { it.isOpen }
    }

    /** A test that goes wrong must fail, not hang. */
    private fun CountDownLatch.within() = assertTrue(await(10, java.util.concurrent.TimeUnit.SECONDS))

    private fun user(text: String) = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
    private fun result(id: String, screen: String) = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("functionResponse",
        JSONObject().put("id", id).put("name", "act").put("response", JSONObject().put("ok", true).put("screen", screen)))))
    private val ask = Turn(user("افتح \"الواتساب\" / open it"), null, "[screen at this step]\nA", now = "Now: 1")

    private fun payload(turns: List<Turn>, jpeg: String? = null, rules: String = "rules", tools: JSONArray = Agent.toolCatalog(), deep: Boolean = false) =
        JSONObject(geminiRequest(rules, turns, tools, jpeg, model, true, deep, append = true))

    private fun send(socket: PlanSocket?, turns: List<Turn> = listOf(ask), jpeg: String? = null, onText: (String) -> Unit = {}) = runBlocking {
        withTimeout(20_000) { Turn(plan.complete(openAi.client, payload(turns, jpeg), model, onText = onText, socket = socket), model) }
    }
    private fun text(turn: Turn) = turn.content.getJSONArray("parts").getJSONObject(0).optString("text")
    private fun http() = openAi.to(OpenAiAuth.RESPONSES)
    private fun failure(block: () -> Unit) = assertThrows(ActionFailed::class.java) { block() }
    private fun JSONObject.items() = getJSONArray("input").let { a -> (0 until a.length()).map(a::getJSONObject) }

    @Test fun aToolRoundSendsOnlyWhatIsNew() {
        val socket = opened()
        val first = send(socket)
        val turns = listOf(ask, first, Turn(result("c1", "B"), null))
        val second = send(socket, turns)
        send(socket, turns + second + Turn(result("c2", "C"), null, harder = true))

        assertEquals(0, http().size)
        assertEquals(1, openAi.upgrades.size)
        assertEquals("Bearer SECRET_TOKEN_1", openAi.upgrades.single().authorization)
        assertEquals("https://api.openai.com/v1/responses", openAi.upgrades.single().url)
        val whole = ResponsesApi.encode(payload(listOf(ask)), model, true)
        assertEquals(whole.keys().asSequence().toSet() - "stream" + "type", got[0].keys().asSequence().toSet())
        assertEquals("response.create", got[0].getString("type"))
        assertEquals(false, got[0].get("store"))
        assertEquals(whole.getJSONArray("input").toString(), got[0].getJSONArray("input").toString())

        assertEquals("resp_c1", got[1].getString("previous_response_id"))
        assertEquals(listOf("function_call_output"), got[1].items().map { it.getString("type") })
        assertEquals("c1", got[1].items().single().getString("call_id"))
        assertEquals(whole.getJSONArray("tools").toString(), got[1].getJSONArray("tools").toString())
        assertEquals("resp_c2", got[2].getString("previous_response_id"))
        assertEquals("The effort update goes along", listOf("function_call_output", "configuration_update", "message"), got[2].items().map { it.getString("type") })
        assertFalse("SECRET" in got.joinToString())
        assertEquals(listOf(null, null, null), reports.toList())
    }

    @Test fun nobodyWaitsForTheConnection() {
        val gate = CountDownLatch(1)
        val socket = PlanSocket(openAi.client.newBuilder().addInterceptor { if (it.request().header("Upgrade") != null) gate.within(); it.proceed(it.request()) }
            .build(), tokens, scope, route, now::get)
        socket.open()
        assertEquals("over http", text(send(socket)))
        gate.countDown()
        until("open") { socket.isOpen }
        send(socket)
        assertEquals(1, got.size)
        assertEquals("One attempt is enough", 1, openAi.upgrades.size)
    }

    @Test fun aRefusedRouteIsNotTriedAgainInThisAppRun() {
        for (status in listOf(200, 302, 400, 403, 404, 405, 426)) {
            openAi.refusal = FakeOpenAi.Answer(status, "")
            openAi.upgrades.clear()
            val own = SocketRoute()
            fun call() = PlanSocket(openAi.client, tokens, scope, own, now::get).also { it.open() }
            val first = call()
            until("refused $status") { !own.usable(Long.MAX_VALUE) }
            repeat(2) { assertEquals("over http", text(send(first))) }
            assertEquals("over http", text(send(call())))
            assertEquals("$status", 1, openAi.upgrades.size)
        }
    }

    @Test fun aServerThatIsBusyIsAskedAgainLater() {
        for (status in listOf(401, 429, 503)) {
            openAi.refusal = FakeOpenAi.Answer(status, "")
            openAi.upgrades.clear()
            now.addAndGet(60_000)
            val socket = PlanSocket(openAi.client, tokens, scope, route, now::get).also { it.open() }
            until("resting") { !route.usable(now.get()) }
            assertEquals("over http", text(send(socket)))
            assertEquals(1, openAi.upgrades.size)
            openAi.refusal = null
            now.addAndGet(30_000)
            assertEquals("over http", text(send(socket)))
            until("open") { socket.isOpen }
            socket.close()
        }
    }

    @Test fun everyProblemBeforeOutputSendsTheSameRequestOverHttpOnce() {
        val created = JSONObject().put("type", "response.created").put("response", JSONObject().put("id", "r"))
        val failed = JSONObject().put("type", "response.failed").put("response", JSONObject().put("error", JSONObject().put("code", "server_error")))
        val cases = mapOf<String, (FakeOpenAi.Peer, JSONObject) -> Boolean>(
            "not found" to say(FakeOpenAi.refused(400, "previous_response_not_found", "previous_response_id")),
            "500" to say(FakeOpenAi.refused(500, "server_error")),
            "429" to say(FakeOpenAi.refused(429, "rate_limit_exceeded")),
            "failed" to say(created, failed),
            "closed" to { _, _ -> false },
            "closed after created" to { peer, _ -> peer.send(created); false },
            "not JSON" to say(JSONObject().put("type", "response.incomplete")),
            "silent" to { _, _ -> true },
        )
        for ((name, broken) in cases) {
            val socket = opened(first = 300)
            openAi.seen.clear(); got.clear()
            val first = send(socket)
            script += broken
            val turns = listOf(ask, first, Turn(result("c$ids", "B"), null))
            assertEquals(name, "over http", text(send(socket, turns)))
            assertEquals(name, 1, http().size)
            assertEquals(name, ResponsesApi.encode(payload(turns), model, true).toString(), http().single().json.toString())
            assertEquals(name, 2, got.size)
            // The next one starts over on a connection that works.
            until("$name: open again") { socket.isOpen }
            send(socket, turns)
            assertEquals(name, 3, got.size)
            assertFalse(name, got[2].has("previous_response_id"))
            socket.close()
        }
    }

    @Test fun aRouteThatIsNotSupportedEndsTheAttempts() {
        val socket = opened()
        script += say(FakeOpenAi.refused(403, "subscription_sharing_route_not_supported"))
        repeat(3) { assertEquals("over http", text(send(socket))) }
        assertEquals(1, got.size)
        assertEquals(1, openAi.upgrades.size)
        assertFalse(route.usable(Long.MAX_VALUE))
        until("closed") { openAi.peers.single().closed }
    }

    @Test fun aRefusalThatHttpDoesNotShareCountsAgainstTheConnection() {
        val socket = opened()
        repeat(2) { script += say(FakeOpenAi.refused(400, "invalid_value", "input[0]")) }
        repeat(4) { assertEquals("over http", text(send(socket))) }
        assertEquals("Two are enough", 2, got.size)

        // A field the model refuses on both ways says nothing about the connection.
        val fair = SocketRoute()
        val other = PlanSocket(openAi.client, tokens, scope, fair, now::get).also { it.open() }
        until("open") { other.isOpen }
        repeat(3) { script += say(FakeOpenAi.refused(400, "unknown_parameter", "input[0].content[0].prompt_cache_breakpoint")) }
        openAi.responses = { seen, out ->
            if ("prompt_cache_breakpoint" in seen.body) FakeOpenAi.reply(out, FakeOpenAi.Answer(400, """{"error":{"code":"unknown_parameter","param":"input[0].content[0].prompt_cache_breakpoint"}}"""))
            else FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("over http")).toTypedArray())
        }
        repeat(3) { ChatGptPlan(tokens, true, mutableSetOf(), mutableSetOf(), mutableSetOf()) { true }.let { p ->
            runBlocking { p.complete(openAi.client, payload(listOf(ask)), model, socket = other) }
        } }
        assertTrue(fair.usable(now.get()))
    }

    @Test fun twoWastedWaitsGiveTheConnectionARest() {
        val socket = opened(first = 200)
        script += { _, _ -> true }
        send(socket)
        until("open again") { socket.isOpen }
        script += { _, _ -> true }
        send(socket)
        repeat(3) { assertEquals("over http", text(send(socket))) }
        assertEquals(2, got.size)
        now.addAndGet(10 * 60_000L)
        send(socket)
        until("open after the rest") { socket.isOpen }
        send(socket)
        assertEquals(3, got.size)
    }

    @Test fun afterOutputNothingIsRepeated() {
        val whole = FakeOpenAi.stream("r", FakeOpenAi.message("click #1\nclick #2"), FakeOpenAi.call("c", "act", """{"lines":[]}"""))
        for (count in 2 until whole.size) for (ending in listOf(null, FakeOpenAi.refused(400, "invalid_value", "tools"), FakeOpenAi.refused(500, "server_error"))) {
            val socket = opened()
            openAi.seen.clear(); got.clear()
            val heard = StringBuilder()
            script += { peer, _ -> peer.send(*whole.take(count).toTypedArray()); ending?.let { peer.send(it) }; ending != null }
            val error = failure { send(socket, onText = heard::append) }
            assertFalse("SECRET" in error.toString())
            assertEquals("$count", 0, http().size)
            assertEquals("$count", 1, got.size)
            assertTrue("click #1\nclick #2".startsWith(heard.toString()))
            socket.close()
        }
    }

    @Test fun theLimitOfAnHourOpensANewConnection() {
        val socket = opened()
        val first = send(socket)
        now.addAndGet(PlanSocket.MAX_AGE)
        val turns = listOf(ask, first, Turn(result("c1", "B"), null))
        assertEquals("over http", text(send(socket, turns)))
        until("open again") { socket.isOpen && openAi.upgrades.size == 2 }
        send(socket, turns)
        assertFalse(got.last().has("previous_response_id"))
        assertTrue(openAi.peers.first().closed)

        // The server may count differently.
        script += say(FakeOpenAi.refused(400, "websocket_connection_limit_reached"))
        assertEquals("over http", text(send(socket, turns)))
        until("open a third time") { socket.isOpen && openAi.upgrades.size == 3 }
        assertTrue(route.usable(now.get()))
    }

    @Test fun aRenewedTokenAndAnotherAccountGetTheirOwnConnection() {
        val socket = opened()
        val first = send(socket)
        token = "SECRET_TOKEN_9"
        val turns = listOf(ask, first, Turn(result("c1", "B"), null))
        assertEquals("over http", text(send(socket, turns)))
        assertEquals("Bearer SECRET_TOKEN_9", http().single().authorization)
        until("open again") { socket.isOpen }
        assertEquals("Bearer SECRET_TOKEN_9", openAi.upgrades.last().authorization)
        send(socket, turns)
        assertEquals(2, got.size)
        assertFalse(got.last().has("previous_response_id"))

        signedOut = true
        assertEquals(PlanProblem.SignInAgain, (failure { send(socket, turns) } as PlanFailed).problem)
        assertFalse(socket.isOpen)
        assertEquals(2, openAi.upgrades.size)
    }

    @Test fun theEndOfTheCallClosesTheConnection() {
        val socket = opened()
        send(socket)
        socket.close()
        until("closed") { openAi.peers.single().closed }
        assertEquals("over http", text(send(socket)))
        assertEquals(1, openAi.upgrades.size)
    }

    @Test fun aCancelledResponseDoesNotHoldUpTheNextOne() = runBlocking {
        val socket = opened()
        val writing = CompletableDeferred<Unit>()
        script += { peer, _ ->
            peer.send(*FakeOpenAi.stream("r", FakeOpenAi.message("a long answer")).take(3).toTypedArray())
            writing.complete(Unit)
            true
        }
        val early = async(Dispatchers.IO) { plan.complete(openAi.client, payload(listOf(ask)), model, socket = socket) }
        withTimeout(5_000) { writing.await(); early.cancelAndJoin() }
        until("the server is told") { openAi.peers.single().closed }
        val next = send(socket)
        assertTrue("It is answered either way", next.content.getJSONArray("parts").length() > 0)
        until("open again") { socket.isOpen }
        got.clear()
        send(socket)
        assertFalse(got.single().has("previous_response_id"))
        assertTrue(route.usable(now.get()))
    }

    @Test fun aSecondRequestAtTheSameTimeGoesOverHttp() = runBlocking {
        val socket = opened()
        val busy = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        script += { peer, _ -> busy.complete(Unit); finish.within(); act(peer, "slow") }
        val first = async(Dispatchers.IO) { plan.complete(openAi.client, payload(listOf(ask)), model, socket = socket) }
        withTimeout(5_000) { busy.await() }
        assertEquals("over http", text(send(socket)))
        finish.countDown()
        withTimeout(5_000) { first.await() }
        assertEquals(1, got.size)
        assertEquals(1, openAi.upgrades.size)
    }

    // ---- when a request continues the last one ----

    private fun chain(payload: JSONObject, before: SocketChain? = null, reply: Turn) =
        SocketChain.after(before, "r", ResponsesApi.encode(payload, model, true), reply.content)
    private fun called(id: String) = Turn(ResponsesApi.result(listOf(FakeOpenAi.reasoning(), FakeOpenAi.call(id, "act", """{"lines":["click #3"]}"""))), model)

    @Test fun onlyAnExactContinuationLeavesAnythingOut() {
        val reply = called("c1")
        val chain = chain(payload(listOf(ask)), reply = reply)
        val more = listOf(ask, reply, Turn(result("c1", "B"), null))
        fun from(payload: JSONObject, name: String = model) = chain.follows(ResponsesApi.encode(payload, name, true))
        val known = ResponsesApi.encode(payload(listOf(ask, reply)), model, true).getJSONArray("input").length()
        assertEquals(known, from(payload(more)))
        assertNull("Nothing new", from(payload(listOf(ask, reply))))
        assertNull("The same request again", from(payload(listOf(ask))))
        assertNull("A correction that skips the reply", from(payload(listOf(ask, Turn(user("no, Telegram"), null, "B")))))
        assertNull("Another model", from(payload(more), "gpt-6.2-sol"))
        assertNull("Other rules", from(payload(more, rules = "other")))
        assertNull("Other tools", from(payload(more, tools = Agent.toolCatalog().apply { remove(0) })))
        assertNull("Another effort", from(payload(more, deep = true)))
        assertNull("A new request after the history was rewritten",
            from(payload(listOf(Turn(user("open it"), null), Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "Done"))), null), ask))))
        val long = "x".repeat(KEPT_TEXT)
        assertNull("Old screens were dropped", from(payload(listOf(ask, reply, Turn(result("c1", long), null)))))
    }

    @Test fun picturesDoNotPileUp() {
        var turns = listOf(ask.pictured(true))
        var chain: SocketChain? = null
        val left = ArrayList<Int?>()
        for (step in 1..4) {
            val request = payload(turns, "JPEG$step")
            val body = ResponsesApi.encode(request, model, true)
            val from = chain?.follows(body)
            left += from
            val sent = PlanSocket.event(body, "r", from).toString()
            assertEquals("Only the newest one is sent", 1, "JPEG\\d".toRegex().findAll(sent).count())
            val reply = called("c$step")
            chain = SocketChain.after(chain.takeIf { from != null }, "r", body, reply.content)
            turns = turns + reply + Turn(result("c$step", "S$step"), null).pictured(true)
        }
        assertEquals("Two old pictures stay, a third starts over", listOf(false, true, true, false), left.map { it != null })
    }

    // ---- the whole chat ----

    private fun phone(): PrefixPhone {
        token = "T" // the one this phone's own plan uses
        return PrefixPhone(openAi, model, scope).also { it.drawn = false; it.socket = opened() }
    }
    private fun PrefixPhone.ask(words: String) { chat.ask(words); until("done") { !chat.busy } }

    @Test fun aWholeTaskRunsEveryStepOnceOnOneConnection() {
        val phone = phone()
        repeat(5) { script += ::answer }
        script += say(*FakeOpenAi.stream("end", FakeOpenAi.message("Done.")).toTypedArray())
        phone.ask("open the pizza app and order the usual")
        assertEquals((1..5).map { "c$it" }, phone.ran.toList())
        assertEquals(listOf(false) + List(5) { true }, got.map { it.has("previous_response_id") })
        assertEquals(0, http().size)

        // The next request keeps only the words of this one, so it is sent in full.
        script += say(*FakeOpenAi.stream("end2", FakeOpenAi.message("Twenty minutes.")).toTypedArray())
        phone.ask("now check the delivery time")
        assertFalse(got.last().has("previous_response_id"))
    }

    @Test fun aConnectionLostInTheMiddleRunsNoStepTwice() {
        val phone = phone()
        script += ::answer
        script += ::answer
        script += { _, _ -> false }
        openAi.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("Done.")).toTypedArray()) }
        phone.ask("open the pizza app and order the usual")
        assertEquals(listOf("c1", "c2"), phone.ran.toList())
        assertEquals(1, http().size)
        assertEquals("Both steps and their results are in the request", 2, http().single().json.items().count { it.getString("type") == "function_call_output" })

        // The call was already written, but its response never finished: it is not run and not asked for again.
        openAi.seen.clear()
        until("open again") { phone.socket!!.isOpen }
        script += { peer, _ ->
            peer.send(*FakeOpenAi.stream("cut", FakeOpenAi.call("cut", "act", """{"lines":["click #3"]}""")).dropLast(1).toTypedArray())
            false
        }
        phone.ask("order another one")
        assertEquals(listOf("c1", "c2"), phone.ran.toList())
        assertEquals(0, http().size)
    }

    @Test fun aCorrectionWhileTheAnswerIsWrittenReplacesIt() {
        val phone = phone()
        val finish = CountDownLatch(1)
        val writing = CountDownLatch(1)
        script += { peer, _ ->
            val events = FakeOpenAi.stream("old", FakeOpenAi.call("old", "act", """{"lines":["click #3"]}"""))
            peer.send(*events.take(2).toTypedArray())
            writing.countDown(); finish.within()
            peer.send(*events.drop(2).toTypedArray())
            true
        }
        script += say(*FakeOpenAi.stream("new", FakeOpenAi.message("Done.")).toTypedArray())
        phone.chat.ask("open the pizza app and order the usual")
        writing.within()
        phone.chat.ask("sorry order the burger instead please")
        finish.countDown()
        until("done") { !phone.chat.busy }
        assertEquals("The old step never ran", emptyList<String>(), phone.ran.toList())
        assertEquals(2, got.size)
        assertFalse("The dropped answer must not stay in the conversation", got[1].has("previous_response_id"))
        assertTrue("burger" in got[1].toString())
    }

    @Test fun stoppingEndsTheResponseAndRunsNothing() {
        val phone = phone()
        val writing = CountDownLatch(1)
        script += { peer, _ ->
            peer.send(*FakeOpenAi.stream("old", FakeOpenAi.call("old", "act", """{"lines":["click #3"]}""")).take(2).toTypedArray())
            writing.countDown()
            true
        }
        phone.chat.ask("open the pizza app and order the usual")
        writing.within()
        phone.chat.stop()
        until("the server is told") { openAi.peers.first().closed }
        assertEquals(emptyList<String>(), phone.ran.toList())
        assertEquals(0, http().size)
        until("open again") { phone.socket!!.isOpen }
        script += say(*FakeOpenAi.stream("new", FakeOpenAi.message("Done.")).toTypedArray())
        phone.ask("open the pizza app and order the usual")
        assertEquals(2, got.size)
    }

    @Test fun theSpeedRowNamesTheTransport() {
        fun shown(socketSteps: Int?, plan: Boolean = true) = RequestTimesText.summary(
            RequestNumbers(plan = plan, answered = 2100, sent = 0, modelSteps = 4, socketSteps = socketSteps), english = true)
        assertEquals("ChatGPT 2.1 s", shown(null))
        assertEquals("ChatGPT 2.1 s · HTTP", shown(0))
        assertEquals("ChatGPT 2.1 s · WebSocket", shown(4))
        assertEquals("ChatGPT 2.1 s · WebSocket 3/4", shown(3))
        assertEquals("Model 2.1 s", shown(0, plan = false))

        val socket = opened()
        fun over(): Boolean? = ModelClock { 0 }.also { clock ->
            runBlocking { kotlinx.coroutines.withContext(clock) { plan.complete(openAi.client, payload(listOf(ask)), model, socket = socket) } }
        }.socket
        assertEquals(true, over())
        script += { _, _ -> false }
        assertEquals("The one that answered counts", false, over())
    }
}
