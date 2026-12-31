package app.jusvoq.android

import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Issue #6. The offline evaluator reads tools/evaluation/app_request.json instead of copying the app's prompt, tools and
 * request layout. This test builds that file from the app's own code and fails when the committed one differs.
 * Everything in it is synthetic. To update it, run this test and then `python tools/evaluation/chat.py --refresh`.
 */
class EvaluationContractTest {
    private val zone = TimeZone.getDefault()

    @Before fun start() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Riyadh"))
        Call.access = SessionAccess()
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
    }

    @After fun reset() {
        TimeZone.setDefault(zone)
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    /** The real chat loop, request builder and encoder. Only the phone and the model's answers are fake. */
    private class Rig(private val model: String, replies: List<List<JSONObject>>) : ChatHands, ChatModel {
        private val time = VirtualTime()
        private val replies = ArrayDeque(replies)
        private val policy = AssistancePolicy(guide = false, drawing = true, silent = false, remember = false)
        val bodies = ArrayList<JSONObject>()
        private val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = false
            override val english = false
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, {}, {}, PendingEnd(), { time.now }) {}

        override val readOnly = false
        override val keepsScreens = true
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        // The same two parts, in the same order, as Agent.systemPrompt for a chat.
        override fun systemPrompt(text: Boolean) = buildString {
            appendLine(AssistantInstructions.build(policy, AssistantInstructions.Channel.CHAT, english = false, quiet = false,
                vision = false, webSearch = true, keepsScreens = true))
            append(AssistantInstructions.context(now = null, apps = APPS, memory = null))
        }
        override fun now() = NOW
        override fun tools(text: Boolean): JSONArray = policy.declarations(Agent.toolCatalog(), text, vision = false)
        override suspend fun seen() = SCREEN
        override suspend fun picture(): String? = null
        override suspend fun run(call: ToolCall): JSONObject {
            val lines = call.args.optJSONArray("lines") ?: JSONArray()
            return actionBatch((0 until lines.length()).map(lines::getString), { SCREEN },
                currentCoroutineContext()[ReplySteps]?.last != false) {
                if (it.text == "missing") throw ActionFailed("no") else "done"
            }
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit) = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            val payload = JSONObject(geminiRequest(system, turns, tools, jpeg, model, vision = false, medium = false, append = true))
            bodies += ResponsesApi.encode(payload, model, vision = false, search = true)
            return Turn(ResponsesApi.result(replies.removeFirst(), search = true), model)
        }

        fun ask(): List<JSONObject> {
            chat.ask(REQUEST)
            time.run()
            assertTrue("Every scripted reply was used", replies.isEmpty())
            return bodies
        }
    }

    private fun act(id: String, vararg lines: String) = FakeOpenAi.call(id, "act", JSONObject().put("lines", JSONArray(lines.toList())).toString())
    private val end = FakeOpenAi.message("ok")

    private fun ask(vararg replies: List<JSONObject>, model: String = ProviderPreset.OpenAI.planner) = Rig(model, replies.toList()).ask()

    private fun outputs(body: JSONObject) = body.getJSONArray("input").let { input ->
        (0 until input.length()).map(input::getJSONObject).filter { it.getString("type") == "function_call_output" }
            .map { JSONObject(it.getString("output")) }
    }

    private fun name(t: Target?): Any = when (t) {
        null -> JSONObject.NULL
        is Target.Ref -> "#${t.id}"
        is Target.Named -> "@${t.text}"
        is Target.At -> "${t.x} ${t.y}"
    }

    private fun parsed(line: String): JSONObject {
        val out = JSONObject().put("line", line)
        val c = try { Lines.parse(line) } catch (_: BadLine) { return out.put("error", true) }
        out.put("verb", c.verb).put("acts", c.acts)
        c.ink?.let { return out.put("shape", it.shape).put("target", name(it.places.firstOrNull())) }
        return out.put("target", name(c.target)).put("text", c.text).put("enter", c.enter).put("with", c.with).put("app", c.app)
    }

    private fun contract(pages: Set<String>, requests: Set<String>): JSONObject {
        val search = JSONObject().put("type", WebSearch.CALL).put("id", "ws_1").put("status", "completed")
            .put("action", JSONObject().put("type", "search").put("queries", JSONArray().put("example")))
        val items = listOf(FakeOpenAi.reasoning(), search, act("a", "click #1"), act("b", "click #2")).onEach { it.put("unknown_field", "x") }
        val (first, second) = ask(items, listOf(end))
        val models = ProviderPreset.OpenAI.choices(ModelRole.Planner).map { it.id }
        for (id in models) {
            // One exported layout stands for every offered model.
            assertTrue(id, ResponsesApi.required(id))
            assertEquals(id, canonical(first), canonical(ask(items, listOf(end), model = id)[0].put("model", first.getString("model"))))
        }
        val failed = outputs(ask(listOf(act("a", "open missing"), act("b", "click #2")), listOf(end)).last())
        val names = listOf("act", "settings", "draw", "screen", "find", "find_contact", "end_call")
        val good = JSONObject().put("ok", true)
        return JSONObject()
            .put("models", JSONArray(models))
            .put("placeholders", JSONObject().put("request", REQUEST).put("screen", SCREEN).put("now", NOW))
            .put("first", first).put("items", JSONArray(items)).put("second", second)
            .put("replayed", JSONArray(ResponsesApi.REPLAYED))
            .put("kept_text", KEPT_TEXT)
            .put("outputs", JSONObject()
                .put("failed", failed[0]).put("not_executed", failed[1])
                .put("rejected", outputs(ask(listOf(act("a", "click #1"), FakeOpenAi.call("b", "end_call", "{}")), listOf(end)).last())[0])
                // The app adds the current screen to a reply without one. The evaluator adds its own.
                .put("already_done", outputs(ask(listOf(act("a", "click #1")), listOf(act("a", "click #1")), listOf(end)).last())[1].apply { remove("screen") }))
            .put("parts", JSONObject().apply { requests.forEach { put(it, Difficulty.parts(it)) } })
            .put("next_step_stands", JSONObject().apply { names.forEach { put(it, nextStepStands(it, good)) } })
            .put("find_miss_stands", nextStepStands("find", JSONObject().put("ok", true).put("found", false)))
            .put("settings", JSONArray(Lines.SETTINGS.sorted()))
            .put("app_settings", JSONArray(Lines.APP_SETTINGS.sorted())).put("switches", JSONArray(Way.entries.map { it.key }.sorted()))
            .put("lines", JSONArray(LINES.map(::parsed)))
            .put("picks", JSONArray(PICKS.map { (wanted, labels) ->
                JSONObject().put("wanted", wanted).put("labels", JSONArray(labels))
                    .put("loose", Rules.pick(wanted, labels) ?: JSONObject.NULL)
                    .put("exact", Rules.exactLabel(wanted, labels) ?: JSONObject.NULL)
            }))
            // Which element a visible name presses, at once and after the wait for late content.
            .put("names", JSONArray(NAMES.map { (wanted, items) ->
                val all = items.map { ScreenText.Called(it.drop(1), "", false, usable = it[0] != 't', listed = it[0] == 'r') }
                JSONObject().put("wanted", wanted).put("items", JSONArray(items)).put("similar", JSONArray(ScreenText.similar(wanted, all)))
                    .put("early", ScreenText.meant(wanted, all) ?: JSONObject.NULL).put("late", ScreenText.meant(wanted, all, late = true) ?: JSONObject.NULL)
            }))
            // The page texts come from the evaluator's cases. The app decides which of their labels are sensitive.
            .put("pages", JSONObject().apply {
                pages.forEach { page ->
                    put(page, JSONObject().apply {
                        page.lines().forEach { label -> Rules.ask(listOf(label), page).takeIf { it != Rules.Ask.NOTHING }?.let { put(label, it.name) } }
                    })
                }
            })
    }

    private fun JSONObject.keyNames() = keys().asSequence().toSet()

    /** The same text for the same content, whatever the order of the keys. */
    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keyNames().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(value.opt(it)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }

    @Test fun theEvaluatorUsesExactlyWhatTheAppSends() {
        val file = File("../tools/evaluation/app_request.json")
        val committed = if (file.exists()) JSONObject(file.readText()) else JSONObject()
        val built = contract(committed.optJSONObject("pages")?.keyNames().orEmpty(), committed.optJSONObject("parts")?.keyNames().orEmpty())
        File("build/evaluation").mkdirs()
        File("build/evaluation/app_request.json").writeText(built.toString(1))
        val changed = (built.keyNames() + committed.keyNames()).filter { canonical(built.opt(it)) != canonical(committed.opt(it)) }
        assertEquals("app_request.json is out of date. Run `python tools/evaluation/chat.py --refresh` and commit it.", emptyList<String>(), changed.sorted())
    }

    private companion object {
        const val REQUEST = "REQUEST_TEXT goes here"
        const val SCREEN = "SCREEN_TEXT goes here"
        const val NOW = "Now: 2026-12-30T10:00+03:00[Asia/Riyadh]"
        const val APPS = "Camera, Chrome, Clock, Gallery, Maps, Messages, Phone, Settings, WhatsApp, YouTube, الكاميرا, المعرض"
        val LINES = listOf(
            "click #12", "tap #1", "- click #3", "`click #3`", "click @\"Wi-Fi settings\"", "click @“اللغة”", "click 500 300", "click 1200 3",
            "click", "click #x", "click #1 #2", "hold #2", "type #4 \"Sara\"", "type #4 \"a \\\"b\\\" c\"", "type \"مرحبا\" enter", "type #4", "type #4 \"a",
            "press back", "press HOME", "press nowhere", "open \"WhatsApp\"", "open Google Maps", "open", "settings wifi", "settings", "settings nowhere",
            "scroll down", "scroll", "scroll left #4", "scroll to @\"Dark theme\"", "scroll to", "scroll sideways", "alarm 07:30 \"Up\"", "alarm 25:00",
            "timer 60", "timer 0", "torch on", "torch", "volume 40%", "volume mute", "volume 101", "media next", "media loud", "set #3 40", "set 40",
            "do #3 Archive", "do #3", "drag 1 2 3 4", "drag 1 2", "wait 300", "say \"hi\"", "link \"https://example.com\"",
            "search \"YouTube\" \"سورة الكهف\"", "search Google Maps \"a \\\"b\\\" \\n c\"", "search \"YouTube\"", "search \"YouTube\" \" \"", "search YouTube cats",
            "route \"Riyadh Park\"", "route \"المطار\" walk", "route \"المطار\" fly", "route Jeddah",
            "switch wifi off", "switch WIFI On", "switch wifi", "switch nfc on", "switch notifications \"YouTube\" off", "switch notifications off", "switch ringer vibrate",
            "switch ringer on", "switch brightness 40%", "switch brightness up", "switch brightness 101", "settings app_info \"YouTube\"", "settings app_info", "settings alarms",
            "dial 5", "refuse",
            "box #3 \"Here\"", "circle #3", "highlight #3", "arrow #3", "label #3", "step 1 #3", "clear", "card #3 \"text\"", "box",
        )
        val PICKS = listOf(
            "Wi-Fi" to listOf("Wi-Fi settings", "Bluetooth settings"), "settings" to listOf("Wi-Fi settings", "Bluetooth settings"),
            "إعدادات اللغة" to listOf("اعدادات اللغه", "اللغة"), "language" to listOf("Language preferences", "Language"),
            "Language" to listOf("Language", "Language"), "missing" to listOf("Language"), "" to listOf("Language"),
            "لغة" to listOf("اللغة", "الشاشة"),
        )
        /** Each item starts with r for a row in a list, b for a button elsewhere or t for plain text. */
        val NAMES = listOf(
            "العائلة" to listOf("rالعائلة الكبيرة · هلا", "rسعد · العائلة وصلت"), "العائلة" to listOf("rالعائلة الكبيرة · هلا", "rالعائله · تمام"),
            "Sara" to listOf("rSara · Hi", "rSara"), "Inbox" to listOf("rInbox, 3 unread"), "WhatsApp" to listOf("bWhatsApp 2 new messages", "tWhatsApp"),
            "واتساب" to listOf("rواتساب، ٣ رسائل جديدة"), "Team" to listOf("rTeam 2", "rTeam 2 updates"), "Save" to listOf("bSave…"), "سارة" to listOf("rسارة ❤"),
            "Send" to listOf("bSend…"), "Wi-Fi" to listOf("bWi\u2011Fi · Connected"), "Network" to listOf("tNetwork"), "Chats" to listOf("bChats, tab, 1 of 4"),
            "" to listOf("bSave"), "missing" to listOf("bSave"),
        )
    }
}
