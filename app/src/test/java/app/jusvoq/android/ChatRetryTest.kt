package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections

/**
 * Issue #10. The real [Chat] turn loop against a scripted model and fake hands. The shared invariant: a failed,
 * cancelled, corrected or reconnected model turn never makes Chat run a tool call that already ran, and a gateway
 * that sends a finished call back (same ID, name and arguments) in one request gets "already done" instead.
 */
class ChatRetryTest {
    @Before @After fun resetSession() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    // ---- fakes ----

    private class Hands : ChatHands {
        val ran = mutableListOf<ToolCall>()
        var afterRun: (ToolCall) -> Unit = {}
        override val readOnly = false
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override suspend fun run(call: ToolCall): JSONObject {
            ran += call
            afterRun(call)
            return JSONObject().put("ok", true).put("done", JSONArray().put("did ${call.name}"))
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            error("no local shortcut in this fixture")
        override suspend fun write(answer: String) {}
        override fun stop() {}
    }

    /** Each step answers one model request. Cancellation is honoured on entry, as the real transports do. */
    private class ScriptModel : ChatModel {
        val steps = ArrayDeque<suspend (List<Turn>) -> Turn>()
        val requests = Collections.synchronizedList(mutableListOf<List<Turn>>())
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            currentCoroutineContext().ensureActive()
            requests += turns.toList()
            val step = steps.removeFirstOrNull() ?: error("unscripted request ${requests.size}")
            return step(turns)
        }
        override suspend fun transcribe(wav: String) = ""
    }

    private class Session(scope: CoroutineScope, model: ChatModel, val hands: Hands = Hands()) {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val memory = Collections.synchronizedList(mutableListOf<List<Line>>())
        val chat = Chat(scope, model, hands, ChatMemory { memory += it }, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { spoken += it }, {}, PendingEnd()) {}

        init {
            Call.access = SessionAccess()
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        suspend fun ask(text: String) {
            chat.ask(text)
            withTimeout(20_000) { while (chat.busy) delay(2) }
        }

        /** The turn is only finished once [keep] stored its line, which happens after a cancel too. */
        suspend fun settled(lines: Int) = withTimeout(5000) { while (memory.size < lines) delay(2) }
    }

    private fun model(vararg parts: JSONObject) =
        Turn(JSONObject().put("role", "model").put("parts", JSONArray(parts.toList())), "fixture")

    private fun said(text: String) = model(JSONObject().put("text", text))

    private fun act(id: String, vararg lines: String) = model(JSONObject().put("functionCall",
        JSONObject().put("id", id).put("name", "act").put("args", JSONObject().put("lines", JSONArray(lines.toList())))))

    private fun carriesCall(turns: List<Turn>) = turns.any { turn ->
        val parts = turn.content.optJSONArray("parts") ?: JSONArray()
        (0 until parts.length()).any { parts.getJSONObject(it).has("functionCall") }
    }

    private fun wire(turns: List<Turn>) = turns.joinToString("\n") { it.content.toString() + (it.observation ?: "") }

    private val english = "open the battery page"
    private val arabic = "افتح صفحة البطارية"

    // ---- retry and turn order ----

    @Test fun quotaAfterAToolResultNeverReRunsItOnTheUsersRetry() = runBlocking {
        for (status in listOf(429, 503)) for (words in listOf(english, arabic)) {
            val model = ScriptModel()
            model.steps += { act("c1", "open \"Settings\"") }
            model.steps += { throw ActionFailed("Provider HTTP $status") }
            model.steps += { said("تم done") }
            val s = Session(this, model)
            s.ask(words)
            assertEquals("$status", 1, s.hands.ran.size)
            assertEquals("$status", 2, model.requests.size)
            assertTrue("$status", s.spoken.single().startsWith("Could not finish: Provider HTTP $status"))
            // The tool result went to the model once, with its ID.
            assertTrue("$status", "\"functionResponse\"" in wire(model.requests[1]) && "\"c1\"" in wire(model.requests[1]))
            // The user asks again. The new request carries words about what ran, never the call itself.
            s.ask(words)
            assertEquals("$status", 1, s.hands.ran.size)
            assertEquals("$status", 3, model.requests.size)
            assertFalse("$status", carriesCall(model.requests[2]))
            assertTrue("$status", "what you did: act" in wire(model.requests[2]))
            assertEquals("$status", "تم done", s.spoken.last())
        }
    }

    @Test fun anUnreadableOrTimedOutModelTurnAfterAToolRunsNothingMore() = runBlocking {
        for (failure in listOf<Exception>(java.io.IOException("reset"), IllegalStateException("odd"), ActionFailed("Incomplete model response"))) {
            val model = ScriptModel()
            model.steps += { act("c1", "scroll down") }
            model.steps += { throw failure }
            val s = Session(this, model)
            s.ask(english)
            assertEquals(1, s.hands.ran.size)
            assertEquals(2, model.requests.size)
            assertEquals(1, s.spoken.size)
        }
    }

    @Test fun cancellingWhileTheNextTurnIsInFlightRunsNothingAndTheNextRequestDoesNotReplay() = runBlocking {
        val model = ScriptModel()
        val reached = CompletableDeferred<Unit>()
        model.steps += { act("c1", "scroll down") }
        model.steps += { reached.complete(Unit); awaitCancellation() }
        model.steps += { said("ok") }
        val s = Session(this, model)
        s.chat.ask(english)
        withTimeout(5000) { reached.await() }
        s.chat.stop()
        s.settled(1)
        assertFalse(s.chat.busy)
        assertEquals(1, s.hands.ran.size)
        assertEquals(2, model.requests.size)
        s.ask(arabic)
        assertEquals(1, s.hands.ran.size)
        assertEquals(3, model.requests.size)
        assertFalse(carriesCall(model.requests[2]))
        assertTrue("stopped by the user" in wire(model.requests[2]))
    }

    @Test fun cancellingRightAfterTheToolResultNeverAsksTheModelAgain() = runBlocking {
        val model = ScriptModel()
        model.steps += { act("c1", "scroll down") }
        model.steps += { act("c2", "scroll up") }
        model.steps += { said("ok") }
        val s = Session(this, model)
        s.hands.afterRun = { s.chat.stop() }
        s.ask(english)
        s.hands.afterRun = {}
        s.settled(1)
        assertEquals(listOf("c1"), s.hands.ran.map { it.id })
        assertEquals(1, model.requests.size)
        // Only the first step is spent. The next request starts over from words and runs its own call.
        s.ask(english)
        assertEquals(listOf("c1", "c2"), s.hands.ran.map { it.id })
        assertFalse(carriesCall(model.requests[1]))
    }

    @Test fun aCorrectionDuringInferenceDropsTheStaleToolAndNeverReRunsTheFinishedOne() = runBlocking {
        for ((first, correction) in listOf(english to "no, open the Wi-Fi page", arabic to "لا، افتح صفحة الواي فاي")) {
            val model = ScriptModel()
            lateinit var s: Session
            model.steps += { act("c1", "open \"Battery\"") }
            // The user speaks while this reply is being written. Its tool belongs to the old request.
            model.steps += { s.chat.ask(correction); act("c2", "press home") }
            model.steps += { act("c3", "open \"Wi-Fi\"") }
            model.steps += { said("done") }
            s = Session(this, model)
            s.ask(first)
            assertEquals(listOf("c1", "c3"), s.hands.ran.map { it.id })
            assertEquals(4, model.requests.size)
            val rebuilt = wire(model.requests[2])
            assertTrue(correction in rebuilt)
            assertFalse("\"c2\"" in rebuilt || "press home" in rebuilt)
            assertEquals("done", s.spoken.last())
        }
    }

    @Test fun aReconnectBetweenToolAndNextTurnCannotReRunACompletedCall() = runBlocking {
        for (line in listOf("open \"Settings\"", "open \"الإعدادات\"")) {
            val model = ScriptModel()
            model.steps += { act("c1", line) }
            // The socket is replaced and the gateway resends what it already delivered.
            model.steps += { Call.access = Call.access.copy(); act("c1", line) }
            model.steps += { said("done") }
            val s = Session(this, model)
            s.ask(english)
            assertEquals(1, s.hands.ran.size)
            assertEquals(3, model.requests.size)
            assertTrue("already_done" in wire(model.requests[2]))
            assertEquals("done", s.spoken.last())
        }
    }

    // ---- the same rules through the real OpenAI-compatible and Claude adapters ----

    private class Route(val name: String, val adapter: PlannerProvider, val claude: Boolean)

    private val routes = listOf(
        Route("OpenAI", PlannerProvider("openai", "https://api.openai.com/v1", "fixture", false), false),
        Route("Custom HTTPS", PlannerProvider("openai", "https://fixture.invalid/v1", "fixture", false), false),
        Route("Claude", PlannerProvider("anthropic", "https://api.anthropic.com/v1", "fixture", false), true),
    )

    private class Gateway(private val replies: List<Pair<Int, String>>) {
        val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val sent = Buffer()
            chain.request().body?.writeTo(sent)
            val index = synchronized(bodies) { bodies.size.also { bodies += sent.readUtf8() } }
            val (status, body) = replies.getOrElse(index) { 599 to "unexpected attempt" }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(body.toResponseBody()).build()
        }.build()
    }

    private class WireModel(private val adapter: PlannerProvider, private val gateway: Gateway) : ChatModel {
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?) =
            Turn(adapter.exchange(gateway.client, JSONObject(geminiRequest(system, turns, tools, null, "fixture", false, false)), "fixture"),
                "fixture")
        override suspend fun transcribe(wav: String) = ""
    }

    private fun toolReply(route: Route, id: String, vararg lines: String): Pair<Int, String> {
        val args = JSONObject().put("lines", JSONArray(lines.toList())).toString()
        return 200 to if (route.claude) {
            """{"stop_reason":"tool_use","content":[{"type":"tool_use","id":"$id","name":"act","input":$args}]}"""
        } else {
            val fn = """{"name":"act","arguments":${JSONObject.quote(args)}}"""
            """{"choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"type":"function","id":"$id","function":$fn}]}}]}"""
        }
    }

    private fun textReply(route: Route, text: String): Pair<Int, String> = 200 to if (route.claude) {
        """{"stop_reason":"end_turn","content":[{"type":"text","text":${JSONObject.quote(text)}}]}"""
    } else {
        """{"choices":[{"index":0,"finish_reason":"stop","message":{"content":${JSONObject.quote(text)}}}]}"""
    }

    private val sameCall = mapOf("English" to "open \"WhatsApp\"", "Arabic" to "open \"واتساب\"")

    @Test fun quotaAfterAToolResultNeverReRunsItOnTheRealRoutes() = runBlocking {
        for (route in routes) for (status in listOf(429, 503)) for ((language, line) in sameCall) {
            val gateway = Gateway(listOf(toolReply(route, "c1", line), status to "private diagnostic",
                textReply(route, "تم done")))
            val s = Session(this, WireModel(route.adapter, gateway))
            val tag = "${route.name} $status $language"
            s.ask(english)
            assertEquals(tag, 1, s.hands.ran.size)
            assertEquals(tag, 2, gateway.bodies.size)
            assertTrue(tag, s.spoken.single().startsWith("Could not finish: Provider HTTP $status"))
            s.ask(english)
            assertEquals(tag, 1, s.hands.ran.size)
            assertEquals(tag, 3, gateway.bodies.size)
            // The retry is a new request in words. It names what ran and sends no tool call or tool result.
            val third = gateway.bodies[2]
            assertFalse(tag, "tool_calls" in third || "tool_use" in third || "tool_call_id" in third || "tool_result" in third)
            assertTrue(tag, "what you did: act" in third)
        }
    }

    @Test fun aResentCompletedCallWithTheSameIdNameAndArgumentsRunsOnce() = runBlocking {
        for (route in routes) for ((language, line) in sameCall) {
            val gateway = Gateway(listOf(toolReply(route, "c1", line), toolReply(route, "c1", line), textReply(route, "done")))
            val s = Session(this, WireModel(route.adapter, gateway))
            val tag = "${route.name} $language"
            s.ask(english)
            assertEquals(tag, listOf("c1"), s.hands.ran.map { it.id })
            assertEquals(tag, 3, gateway.bodies.size)
            // The model is told, in the result for that ID, that nothing ran again.
            assertTrue(tag, "Already done" in gateway.bodies[2] && "already_done" in gateway.bodies[2])
            assertEquals(tag, "done", s.spoken.last())
        }
    }

    @Test fun theSameIdWithDifferentArgumentsRuns() = runBlocking {
        val other = mapOf("English" to "open \"Camera\"", "Arabic" to "open \"الكاميرا\"")
        for (route in routes) for ((language, line) in sameCall) {
            val gateway = Gateway(listOf(toolReply(route, "c1", line), toolReply(route, "c1", other.getValue(language)),
                textReply(route, "done")))
            val s = Session(this, WireModel(route.adapter, gateway))
            val tag = "${route.name} $language"
            s.ask(english)
            assertEquals(tag, listOf(line, other.getValue(language)), s.hands.ran.map { it.args.getJSONArray("lines").getString(0) })
            assertFalse(tag, "already_done" in gateway.bodies[2])
        }
    }

    @Test fun aSpellingVariantOfArabicArgumentsIsADifferentCall() = runBlocking {
        for (route in routes) {
            val gateway = Gateway(listOf(toolReply(route, "c1", "type \"مرحبا\""), toolReply(route, "c1", "type \"مرحباً\""),
                textReply(route, "done")))
            val s = Session(this, WireModel(route.adapter, gateway))
            s.ask(arabic)
            assertEquals(route.name, 2, s.hands.ran.size)
        }
    }

    @Test fun theSameIdAndArgumentsInANewUserRequestRuns() = runBlocking {
        for (route in routes) for ((language, line) in sameCall) {
            val gateway = Gateway(listOf(toolReply(route, "c1", line), textReply(route, "first"),
                toolReply(route, "c1", line), textReply(route, "second")))
            val s = Session(this, WireModel(route.adapter, gateway))
            val tag = "${route.name} $language"
            s.ask(english)
            s.ask(english)
            assertEquals(tag, listOf("c1", "c1"), s.hands.ran.map { it.id })
            assertEquals(tag, 4, gateway.bodies.size)
            assertFalse(tag, gateway.bodies.any { "already_done" in it })
            assertEquals(tag, "second", s.spoken.last())
        }
    }

    @Test fun aDifferentIdWithTheSameArgumentsRuns() = runBlocking {
        for (route in routes) for ((language, line) in sameCall) {
            val gateway = Gateway(listOf(toolReply(route, "c1", line), toolReply(route, "c2", line), textReply(route, "done")))
            val s = Session(this, WireModel(route.adapter, gateway))
            s.ask(english)
            assertEquals("${route.name} $language", listOf("c1", "c2"), s.hands.ran.map { it.id })
        }
    }

    // ---- the matching rule on its own ----

    private fun call(id: String, name: String, args: String) = ToolCall(id, name, JSONObject(args))

    @Test fun onlyAnExactIdNameAndArgumentsMatchIsAlreadyDone() {
        val done = CompletedCalls()
        val base = call("c1", "act", """{"lines":["open \"واتساب\"","scroll down"]}""")
        assertFalse(done.has(base))
        done.add(base)
        assertTrue(done.has(call("c1", "act", """{"lines":["open \"واتساب\"","scroll down"]}""")))
        // Key order is not a difference. The order of commands is.
        assertFalse(done.has(call("c1", "act", """{"lines":["scroll down","open \"واتساب\""]}""")))
        assertFalse(done.has(call("c1", "draw", """{"lines":["open \"واتساب\"","scroll down"]}""")))
        assertFalse(done.has(call("c2", "act", """{"lines":["open \"واتساب\"","scroll down"]}""")))
        assertFalse(done.has(call("c1", "act", """{"lines":["open \"واتساب\""]}""")))
        done.add(call("k", "find", """{"target":"x","exact":true,"mark":null}"""))
        assertTrue(done.has(call("k", "find", """{"mark":null,"exact":true,"target":"x"}""")))
        assertFalse(done.has(call("k", "find", """{"target":"x","exact":false,"mark":null}""")))
    }

    @Test fun aCallWithoutAnIdIsNeverMatched() {
        val done = CompletedCalls()
        val bare = call("", "screen", "{}")
        done.add(bare)
        assertFalse(done.has(bare))
        assertFalse(done.has(call("", "screen", "{}")))
    }

    @Test fun readingTheScreenAgainIsNeverRefused() {
        val done = CompletedCalls()
        val look = call("call_0", "screen", "{}")
        done.add(look)
        assertFalse(done.has(look))
        assertFalse(done.has(call("call_0", "screen", "{}")))
    }
}
