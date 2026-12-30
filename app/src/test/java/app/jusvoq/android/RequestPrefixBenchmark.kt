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
import org.junit.Before
import org.junit.Test
import java.util.Random

/**
 * Issue #75. What each step of a chat on the ChatGPT plan uploads, and how much of it the provider has already seen.
 * The real [Chat], request builder, plan route and HTTP client talk to a local fake server. Screens, apps and pictures
 * are synthetic. Provider time, a phone's processor and its network are not measured.
 */
class RequestPrefixBenchmark {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    internal class Step(val bytes: Int, val pictures: Int, val text: Int, val reused: Int, val buildMs: Double)

    @Test fun report() {
        for (model in listOf("gpt-6.1-terra", "gpt-6.2-sol")) {
            val runs = (1..15).map { run(model) }.drop(5)
            runs.first().forEachIndexed { i, s ->
                val ms = runs.map { it[i].buildMs }.sorted()[runs.size / 2]
                println("PREFIX %s request %d step %d: %d bytes, %d pictures, text %d, reusable %d, local %.1f ms".format(
                    model, if (i < 6) 1 else 2, if (i < 6) i + 1 else i - 5, s.bytes, s.pictures, s.text, s.reused, ms))
            }
        }
    }

    /** One request with five actions and an answer, then a second one with one action. */
    private fun run(model: String): List<Step> = FakeOpenAi().use { server ->
        val sentAt = ArrayList<Long>()
        val script = ArrayDeque((1..5).map { act(it) } + FakeOpenAi.message("Done.") + act(6) + FakeOpenAi.message("Done."))
        server.responses = { _, out ->
            sentAt += System.nanoTime()
            FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.reasoning(), script.removeFirst()).toTypedArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val phone = PrefixPhone(server, model, scope)
        try {
            for (words in listOf("open the pizza app and order the usual", "now check the delivery time")) {
                phone.readyAt += System.nanoTime()
                runBlocking { phone.chat.ask(words); withTimeout(20_000) { while (phone.chat.busy) delay(1) } }
            }
        } finally { scope.cancel() }
        val bodies = server.to(OpenAiAuth.RESPONSES).map { it.body }
        check(bodies.size == 8 && script.isEmpty())
        val rendered = bodies.map { RenderedRequest.of(JSONObject(it)) }
        bodies.indices.map { i ->
            Step(bodies[i].toByteArray().size, rendered[i].pictures, rendered[i].length, rendered[i].reuses(rendered.take(i)),
                (sentAt[i] - phone.readyAt[i]) / 1e6)
        }
    }

    private fun act(n: Int) = FakeOpenAi.call("c$n", "act", """{"lines":["click #${n * 3}"]}""")
}

/**
 * One request in the order the model reads it: tools, then every content block, with a hash for each picture.
 * [marks] and [ends] count blocks: where an explicit breakpoint is, and where a message ends that the provider may look at.
 */
internal class RenderedRequest(private val blocks: List<String>, private val marks: List<Int>, private val ends: List<Int>, val pictures: Int) {
    val length = blocks.sumOf { it.length }
    val explicit = marks.size
    /** Text up to the last explicit breakpoint. */
    val marked = blocks.take(marks.lastOrNull() ?: 0).sumOf { it.length }

    /**
     * Text the provider can skip when it has already read [before]. Since GPT-5.6 it saves a request only at its explicit
     * breakpoints and at the end of its last message, and looks only at the explicit breakpoints and message ends of the
     * next one (developers.openai.com/api/docs/guides/prompt-caching).
     */
    fun reuses(before: List<RenderedRequest>): Int = before.maxOfOrNull { old ->
        (old.marks + old.ends.takeLast(1)).filter { it in marks || it in ends.takeLast(21) }
            .filter { blocks.size >= it && blocks.take(it) == old.blocks.take(it) }
            .maxOfOrNull { blocks.take(it).sumOf(String::length) } ?: 0
    } ?: 0

    companion object {
        fun of(body: JSONObject): RenderedRequest {
            var pictures = 0
            val marks = ArrayList<Int>()
            val ends = ArrayList<Int>()
            val blocks = arrayListOf(body.optJSONArray("tools").toString() + body.optJSONObject("reasoning") + body.optString("instructions"))
            val input = body.getJSONArray("input")
            for (i in 0 until input.length()) {
                val item = input.getJSONObject(i)
                val content = item.optJSONArray("content")
                if (content == null) blocks += item.toString() else for (k in 0 until content.length()) {
                    val block = JSONObject(content.getJSONObject(k).toString())
                    val marked = block.remove("prompt_cache_breakpoint") != null
                    val shown = if (block.optString("type") == "input_image") "picture ${block.toString().hashCode()}".also { pictures++ } else block.toString()
                    blocks += (if (k == 0) item.getString("role") + " " else "") + shown
                    if (marked) marks += blocks.size
                }
                if (item.optString("role") == "user" || item.getString("type") == "function_call_output") ends += blocks.size
            }
            return RenderedRequest(blocks, marks, ends, pictures)
        }
    }
}

/** A phone whose screen changes with every step, with the app's real instructions and tools. */
internal class PrefixPhone(private val server: FakeOpenAi, private val model: String, scope: CoroutineScope) : ChatHands, ChatModel {
    val readyAt = ArrayList<Long>()
    @Volatile var vision = true
    /** Every page has something only a picture shows, so each step sends one. */
    @Volatile var drawn = true
    @Volatile var window: Any? = null
    /** The open connection of issue #75, when a test uses one. */
    @Volatile var socket: PlanSocket? = null
    val ran = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun window() = window
    private val random = Random(7)
    private var page = 0
    private var minute = 0
    private val policy = AssistancePolicy(guide = false, drawing = true, silent = false, remember = true)
    private val plan = ChatGptPlan(object : PlanTokens {
        override suspend fun access(stale: String?) = "T"
        override fun report(problem: PlanProblem?, detail: String) = Unit
    }, true, mutableSetOf(), mutableSetOf()) { true }
    private val apps = (1..90).joinToString(", ") { "Example app $it" }
    private val earlier = (1..20).joinToString("\n") { "User: earlier request $it\nYou: earlier answer $it" }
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
    override fun systemPrompt(text: Boolean) = AssistantInstructions.build(policy, AssistantInstructions.Channel.CHAT, true,
        quiet = false, vision = true, webSearch = true, keepsScreens = true) + "\n" + AssistantInstructions.context(null, apps, earlier)
    override fun now() = "Now: 2026-01-01T10:${10 + minute++}:00+03:00[Asia/Riyadh]"
    override fun tools(text: Boolean): JSONArray = policy.declarations(Agent.toolCatalog(), text, true)
    override suspend fun seen() = "Example app page $page\n" + (1..45).joinToString("\n") { "#${page * 45 + it} button \"Item $it of page $page\" ${it * 7} ${it * 20}" } +
        if (drawn) "\n" + PictureRule.GAPS else ""
    /** As many bytes as a real 720 px wide JPEG. */
    override suspend fun picture(): String? = if (!vision) null else java.util.Base64.getEncoder().encodeToString(ByteArray(PICTURE).also(random::nextBytes))
    override suspend fun run(call: ToolCall): JSONObject {
        page++
        ran += call.id
        return JSONObject().put("ok", true).put("done", JSONArray().put("pressed")).put("screen", seen()).also { readyAt += System.nanoTime() }
    }
    override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
    override suspend fun write(answer: String) {}
    override fun stop() {}
    override suspend fun transcribe(wav: String) = ""
    override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?) =
        Turn(plan.complete(server.client, JSONObject(geminiRequest(system, turns, tools, jpeg, model, true, false, append = keepsScreens && guard == null)),
            model, search = true, socket = socket), model)

    private companion object { const val PICTURE = 75_000 }
}
