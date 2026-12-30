package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Random

/**
 * Issue #75. What five typical requests cost on the ChatGPT plan: model requests, uploaded bytes, pictures and reusable text.
 * The real [Chat], request builder, plan route and HTTP client talk to a local fake server. The phone and the model's
 * replies are synthetic, and the replies are the same for every version of the app. The provider's time is not measured.
 */
class TypicalRequestsBenchmark {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    internal class Case(val name: String, val words: String, val pages: List<String>, val replies: List<JSONObject>)
    internal class Cost(val requests: Int, val bytes: Int, val pictures: Int, val text: Int, val reused: Int, val localMs: Double, val efforts: String)

    @Test fun report() {
        for (case in CASES) {
            val runs = (1..15).map { run(case) }.drop(5)
            val c = runs.first()
            println("TYPICAL %s: %d requests, %d bytes, %d pictures, reusable %d of %d, local %.1f ms, effort %s".format(
                case.name, c.requests, c.bytes, c.pictures, c.reused, c.text, runs.map { it.localMs }.sorted()[runs.size / 2], c.efforts))
        }
    }

    companion object {
        private fun rows(app: String, vararg labels: String) = "app: $app\n" + (labels.toList() + (1..24).map { "Other row $it" })
            .mapIndexed { i, label -> "#${i + 1} button \"$label\" (500 ${40 + i * 30})" }.joinToString("\n") + "\n"

        private fun act(id: Int, line: String, finishes: Boolean = false) = FakeOpenAi.call("c$id", "act",
            JSONObject().put("lines", JSONArray().put(line)).apply { if (finishes) put("finishes", true) }.toString())

        private val home = rows("com.example.launcher", "Pizza", "Mail", "Maps")
        private val menu = rows("com.example.pizza", "Offers", "My orders", "Search")
        private val dark = "#90 switch \"Dark theme\" %s (500 900)\n"
        private val display = rows("com.android.settings", "Brightness", "Font size")

        internal val CASES = listOf(
            Case("open an app and tap a row", "could you open the pizza app and tap My orders", listOf(home, menu, rows("com.example.pizza", "Order 12")),
                listOf(act(1, "open \"Pizza\""), act(2, "click #2"), FakeOpenAi.message("Your orders are open."))),
            Case("change a setting", "please make the phone dark", listOf(home, display + dark.format("off"), display + dark.format("on")),
                listOf(act(1, "settings display"), act(2, "click #90", finishes = true), FakeOpenAi.message("Dark theme is on."))),
            Case("search inside an app", "search for margherita in this app", listOf(menu, rows("com.example.pizza", "Search field"), rows("com.example.pizza", "Margherita")),
                listOf(act(1, "click #3"), act(2, "type #1 \"margherita\" enter"), FakeOpenAi.message("Here are the results."))),
            Case("ask what is on screen", "what do you see on my screen", listOf(menu), listOf(FakeOpenAi.message("A pizza menu with offers."))),
            Case("five step task", "order the usual pizza to my home", listOf(home, menu) + (1..4).map { rows("com.example.pizza", "Step $it") },
                listOf(act(1, "open \"Pizza\"")) + (2..5).map { act(it, "click #$it") } + FakeOpenAi.message("The order is ready to confirm.")),
        )

        internal fun run(case: Case, model: String = "gpt-6.1-terra"): Cost = FakeOpenAi().use { server ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val readyAt = ArrayList<Long>()
            val sentAt = ArrayList<Long>()
            val replies = ArrayDeque(case.replies)
            server.responses = { _, out ->
                sentAt += System.nanoTime()
                FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.reasoning(), replies.removeFirst()).toTypedArray())
            }
            try {
                val phone = TypicalPhone(server, model, scope, case.pages, readyAt)
                readyAt += System.nanoTime()
                runBlocking { phone.chat.ask(case.words); withTimeout(20_000) { while (phone.chat.busy) delay(1) } }
            } finally { scope.cancel() }
            val bodies = server.to(OpenAiAuth.RESPONSES).map { it.body }
            val sent = bodies.map { RenderedRequest.of(JSONObject(it)) }
            Cost(bodies.size, bodies.sumOf { it.toByteArray().size }, sent.sumOf { it.pictures }, sent.sumOf { it.length },
                sent.indices.sumOf { sent[it].reuses(sent.take(it)) }, sentAt.indices.sumOf { (sentAt[it] - readyAt[it]) / 1e6 },
                bodies.map { JSONObject(it).getJSONObject("reasoning").getString("effort") }.distinct().joinToString("+"))
        }
    }

    private class TypicalPhone(
        private val server: FakeOpenAi, private val model: String, scope: CoroutineScope, private val pages: List<String>, private val readyAt: MutableList<Long>,
    ) : ChatHands, ChatModel {
        private val random = Random(7)
        private var page = 0
        private val policy = AssistancePolicy(guide = false, drawing = true, silent = false, remember = true)
        private val plan = ChatGptPlan(object : PlanTokens {
            override suspend fun access(stale: String?) = "T"
            override fun report(problem: PlanProblem?, detail: String) = Unit
        }, true, mutableSetOf(), mutableSetOf()) { true }
        val chat = Chat(scope, this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, {}, {}, PendingEnd()) {}

        init {
            Call.access = SessionAccess()
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        override val readOnly = false
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override val keepsScreens = true
        override fun systemPrompt(text: Boolean) = AssistantInstructions.build(policy, AssistantInstructions.Channel.CHAT, true, quiet = false,
            vision = true, webSearch = true, keepsScreens = true) + "\n" + AssistantInstructions.context(null, (1..90).joinToString { "Example app $it" }, "")
        override fun now() = "Now: 2026-01-01T10:10:00+03:00[Asia/Riyadh]"
        override fun tools(text: Boolean): JSONArray = policy.declarations(Agent.toolCatalog(), text, true)
        override suspend fun seen() = pages[page]
        /** As many bytes as a real 720 px wide JPEG. */
        override suspend fun picture(): String = java.util.Base64.getEncoder().encodeToString(ByteArray(75_000).also(random::nextBytes))
        override suspend fun run(call: ToolCall): JSONObject {
            val line = call.args.getJSONArray("lines").getString(0)
            return actionBatch(listOf(line), { seen() }, currentCoroutineContext()[ReplySteps]?.last != false) {
                page++
                if (it.verb == "open") "opened ${it.text}" else "done"
            }.also { readyAt += System.nanoTime() }
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?) =
            Turn(plan.complete(server.client, JSONObject(geminiRequest(system, turns, tools, jpeg, model, true, false, append = true)), model, search = true), model)
    }
}
