package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. The real chat loop and request builder decide what each step carries. Phone and model are synthetic. */
class LighterStepsTest {
    @Before fun start() {
        Call.access = SessionAccess()
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        ResponsesApi.fixedEffort.clear()
    }

    @After fun reset() {
        ResponsesApi.fixedEffort.clear()
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private val good = JSONObject().put("ok", true)
    private fun page(n: Int, app: String = "com.example.app") = "app: $app\n" + (1..5).joinToString("") { "#${n * 10 + it} button \"Item $it of page $n\" (1 2)\n" }
    private fun act(line: String, finishes: Boolean = false) = "act" to JSONObject().put("lines", JSONArray().put(line)).apply { if (finishes) put("finishes", true) }
    private val look = "screen" to JSONObject().put("picture", true)

    private inner class Rig(val model: String = "gpt-6.1-terra", private val medium: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val bodies = ArrayList<JSONObject>()
        val results = ArrayDeque<JSONObject>()
        val script = ArrayDeque<Pair<String, JSONObject>>()
        val spoken = ArrayList<String>()
        val saved = ArrayList<Line>()
        var screen = page(0)
        var camera = true
        var shots = 0
        private var id = 0
        /** The calls of one reply that has several. */
        var both = emptyList<Pair<String, JSONObject>>()
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { saved += it }, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { spoken += it }, {}, PendingEnd(), { time.now }) {}

        override val readOnly = false
        override val keepsScreens = true
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = screen
        override suspend fun picture(): String? { shots++; return if (camera) "JPEG" else null }
        override suspend fun run(call: ToolCall): JSONObject = results.removeFirstOrNull() ?: JSONObject(good.toString()).put("done", JSONArray().put("done")).put("screen", screen)
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit) = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            bodies += ResponsesApi.encode(JSONObject(geminiRequest(system, turns, tools, jpeg, model, true, medium, append = true)), model, true)
            if (both.isNotEmpty()) return Turn(ResponsesApi.result(both.map { FakeOpenAi.call("c${id++}", it.first, it.second.toString()) }), model).also { both = emptyList() }
            val call = script.removeFirstOrNull()
            val item = if (call == null) FakeOpenAi.message("Done.") else FakeOpenAi.call("c${id++}", call.first, call.second.toString())
            return Turn(ResponsesApi.result(listOf(item)), model)
        }

        fun ask(words: String, vararg calls: Pair<String, JSONObject>) = apply {
            script += calls
            chat.ask(words)
            time.run()
        }

        /** "p" for a picture, "t" for text only, in the order of the requests. */
        fun pictures() = bodies.joinToString("") { if ("input_image" in it.toString()) "p" else "t" }
        fun efforts() = bodies.map { it.getJSONObject("reasoning").getString("effort") + "+" + it.toString().split("configuration_update").size.minus(1) }
    }

    @Test fun ordinaryStepsCarryTextOnlyAndLowEffort() {
        val rig = Rig().ask("could you open the pizza menu", act("click #1"), act("click #2"))
        assertEquals("ttt", rig.pictures())
        assertEquals(0, rig.shots)
        assertEquals(List(3) { "low+0" }, rig.efforts())
        assertFalse(PICTURE_MARKER in rig.bodies.last().toString())
    }

    @Test fun aPictureComesForLooksForPoorScreensAndAfterAFailure() {
        assertEquals("pp", Rig().ask("what color is the first item", act("click #1")).pictures())
        assertEquals("p", Rig().apply { screen = "app: x\n" }.ask("could you open the menu").pictures())
        val failed = Rig()
        failed.results += JSONObject().put("ok", false).put("error", "element #1 is gone").put("screen", page(0))
        failed.ask("could you open the menu", act("click #1"), act("click #2"))
        assertEquals("tpt", failed.pictures())
        assertEquals("The rest of the request thinks harder", listOf("low+0", "low+1", "low+1"), failed.efforts())
        val next = failed.ask("now open the orders").bodies.last()
        assertFalse("The next request starts again with little", "configuration_update" in next.toString())
    }

    @Test fun theModelCanAskForAPictureAndIsToldWhenThereIsNone() {
        val rig = Rig().ask("could you open the menu", look)
        assertEquals("tp", rig.pictures())
        assertEquals("Taken once", 1, rig.shots)
        val blind = Rig().apply { camera = false }.ask("could you open the menu", look)
        assertEquals("tt", blind.pictures())
        assertEquals("Not tried again after saying there is none", 1, blind.shots)
        assertTrue("could not be taken" in blind.bodies.last().toString())
        assertFalse(PICTURE_MARKER in blind.bodies.last().toString())
    }

    @Test fun aResultWithoutAScreenStillGetsOne() {
        val rig = Rig().apply { results += JSONObject().put("ok", true).put("found", true).put("element", "#2 button") }
        rig.screen = page(0)
        rig.ask("could you find the second item", "find" to JSONObject().put("target", "Item 2"))
        val text = rig.bodies.last().getJSONArray("input").let { it.getJSONObject(it.length() - 1) }.getString("output")
        assertTrue("Item 2 of page 0" in JSONObject(text).getString("screen"))
        assertEquals("tt", rig.pictures())
    }

    @Test fun theSameStepAgainWithoutAChangeThinksHarder() {
        val rig = Rig().ask("could you open the menu", act("click #1"), act("click #1"))
        assertEquals("ttp", rig.pictures())
        assertEquals(listOf("low+0", "low+0", "low+1"), rig.efforts())
    }

    @Test fun anUpdateStandsBeforeAUserMessageAndNeverRewritesWhatWasSent() {
        val rig = Rig()
        rig.results += JSONObject().put("ok", false).put("error", "gone").put("screen", page(0))
        rig.camera = false
        rig.ask("could you open the menu", act("click #1"), act("click #2"), act("click #3"))
        for (body in rig.bodies.drop(1)) {
            val input = body.getJSONArray("input").let { a -> (0 until a.length()).map(a::getJSONObject) }
            val i = input.indexOfFirst { it.getString("type") == "configuration_update" }
            assertEquals("""{"effort":"medium"}""", input[i].getJSONObject("reasoning").toString())
            assertEquals("user", input[i + 1].getString("role"))
            assertEquals("function_call_output", input[i - 1].getString("type"))
        }
        val sent = rig.bodies.map(RenderedRequest::of)
        assertEquals("All of the request before", sent[1].length, sent[2].reuses(sent.take(2)))
        val hard = Rig().ask("open the menu, then compare the prices, then tell me the cheapest").bodies.single().getJSONArray("input")
        assertEquals("configuration_update", hard.getJSONObject(hard.length() - 2).getString("type"))
    }

    @Test fun theUsersOwnSettingAndOlderModelsUseOneEffortForTheWholeRequest() {
        val words = "find the cheapest pizza here"
        assertEquals(listOf("medium+0"), Rig(medium = true).ask(words).efforts())
        assertEquals(listOf("medium+0"), Rig(model = "gpt-5.6").ask(words).efforts())
        assertEquals(listOf("low+1"), Rig().ask(words).efforts())
    }

    @Test fun aConfirmedLastCommandEndsTheTurnWithoutAnotherRequest() {
        val opened = Rig()
        opened.results += JSONObject().put("ok", true).put("done", JSONArray().put("opened Pizza")).put("screen", page(1))
        opened.ask("could you open the pizza place", act("open \"Pizza\"", finishes = true))
        assertEquals(1, opened.bodies.size)
        assertEquals("An opened app is its own answer", emptyList<String>(), opened.spoken)
        assertTrue("opened Pizza" in opened.ask("what did you do").bodies.last().toString())

        val switch = "#90 switch \"Dark theme\" off (1 2)\n"
        val toggled = Rig().apply { screen = page(0) + switch }
        toggled.results += JSONObject().put("ok", true).put("done", JSONArray().put("pressed")).put("screen", page(0) + switch.replace("off", "on"))
        toggled.ask("make the phone dark please", act("click #90", finishes = true))
        assertEquals(1, toggled.bodies.size)
        assertEquals(listOf("Dark theme is on."), toggled.spoken)
        assertEquals("Dark theme is on.", toggled.saved.last().text)
    }

    @Test fun theModelLooksAgainWhenAnythingIsLeftOrUnconfirmed() {
        fun requests(words: String, call: Pair<String, JSONObject>, ok: Boolean = true) = Rig().apply {
            results += JSONObject().put("ok", ok).put("done", JSONArray().put("opened Pizza")).put("screen", page(1))
        }.ask(words, call).bodies.size
        assertEquals("Not marked", 2, requests("could you open the pizza place", act("open \"Pizza\"")))
        assertEquals("Failed", 2, requests("could you open the pizza place", act("open \"Pizza\"", true), ok = false))
        assertEquals("A second part", 2, requests("could you open the pizza place and order", act("open \"Pizza\"", true)))
        assertEquals("A question", 2, requests("is the pizza place open?", act("open \"Pizza\"", true)))
        assertEquals("A press proves nothing", 2, requests("could you press the pizza", act("click #1", true)))
    }

    private val theme = "#90 switch \"Dark theme\" %s (1 2)\n"
    private val bold = "#91 switch \"Bold text\" %s (1 2)\n"
    private val display = page(4, "com.android.settings")
    private fun lines(vararg lines: String) = "act" to JSONObject().put("lines", JSONArray(lines.toList())).put("finishes", true)
    private fun done(screen: String, vararg receipts: String, ok: Boolean = true) =
        JSONObject().put("ok", ok).put("done", JSONArray(receipts.toList())).put("screen", screen)
    private val youTube = AppLinks.results("YouTube")
    private val dark = Ways.receipt("dark_mode", "", "on")
    private val quiet = "media volume is 20%"

    /** One task: the words, the screen at the start, and what the model and the phone do. The model always has a last sentence ready. */
    private fun task(name: String, words: String, start: String, vararg steps: Pair<Pair<String, JSONObject>, JSONObject>): Rig {
        val rig = Rig().apply { screen = start }
        rig.results += steps.map { it.second }
        rig.ask(words, *steps.map { it.first }.toTypedArray())
        println("TASK %s: %d requests, says %s".format(name, rig.bodies.size, rig.spoken))
        return rig
    }

    @Test fun severalCommandsThatAreAllProvedNeedNoRequestToConfirmThem() {
        fun check(name: String, requests: Int, says: String?, rig: Rig) {
            assertEquals(name, requests, rig.bodies.size)
            assertEquals(name, listOfNotNull(says), rig.spoken)
        }
        check("two settings", 1, "Dark mode is on. Volume 20%.", task("two settings", "could you turn on dark mode and make the volume 20", page(0),
            lines("switch dark_mode on", "volume 20") to done(page(0), dark, quiet)))
        check("volume, then an app", 1, "Volume 20%.", task("volume, then an app", "please put the volume at 20 and open the pizza app", page(0),
            lines("volume 20", "open \"Pizza\"") to done(page(1), quiet, "opened Pizza")))
        check("an app and a search in it", 1, "Results are open in YouTube.", task("an app and a search in it", "could you open YouTube and search for desert drives", page(0),
            lines("open \"YouTube\"", "search \"YouTube\" \"desert drives\"") to done(page(1), "opened YouTube", youTube)))
        check("two switches on one page", 1, "Dark theme is on. Bold text is on.", task("two switches on one page", "turn on the dark theme and bold text here please",
            display + theme.format("off") + bold.format("off"),
            lines("click #90", "click #91") to done(display + theme.format("on") + bold.format("on"), "pressed", "pressed")))
        check("a settings page, then two switches", 2, "Dark theme is on. Bold text is on.", task("a settings page, then two switches",
            "could you open the display settings, turn on the dark theme and bold text", page(0),
            act("settings display") to done(display + theme.format("off") + bold.format("off"), "Requested settings display"),
            lines("click #90", "click #91") to done(display + theme.format("on") + bold.format("on"), "pressed", "pressed")))
        // Nothing on the phone proves that a video plays, so the model still looks at the page.
        check("the first video", 3, "Done.", task("the first video", "open YouTube, search for desert drives, play the first", page(0),
            act("search \"YouTube\" \"desert drives\"") to done(page(1), youTube), lines("click #11") to done(page(2, "com.google.android.youtube"), "pressed")))
    }

    @Test fun severalCallsOfOneReplyCountLikeSeveralLines() {
        val rig = Rig()
        rig.both = listOf(act("switch dark_mode on"), lines("volume 20"))
        rig.results += listOf(JSONObject().put("ok", true).put("done", JSONArray().put(dark)), done(page(0), quiet))
        rig.ask("could you turn on dark mode and make the volume 20")
        assertEquals(1, rig.bodies.size)
        assertEquals(listOf("Dark mode is on. Volume 20%."), rig.spoken)
    }

    @Test fun oneCommandWithoutProofOrAMissingPartStillNeedsTheModel() {
        fun requests(words: String, step: Pair<String, JSONObject>, result: JSONObject, start: String = page(0)) = task("still a look", words, start, step to result).bodies.size
        val both = lines("switch dark_mode on", "volume 20")
        assertEquals("A question", 2, requests("is dark mode on? turn it on and make the volume 20", both, done(page(0), dark, quiet)))
        assertEquals("A third part", 2, requests("turn on dark mode, make the volume 20 and order a pizza", both, done(page(0), dark, quiet)))
        assertEquals("The second failed", 2, requests("could you turn on dark mode and make the volume 20", both, done(page(0), dark, ok = false)))
        assertEquals("A press first", 2, requests("could you add the pizza and make the volume 20", lines("click #1", "volume 20"), done(page(0), "pressed", quiet)))
        assertEquals("Words typed first", 2, requests("could you write hello and make the volume 20", lines("type #1 \"hello\"", "volume 20"), done(page(0), "typed", quiet)))
        assertEquals("Results not there yet", 2, requests("could you open YouTube and search for desert drives",
            lines("open \"YouTube\"", "search \"YouTube\" \"desert drives\""), done(page(1), "opened YouTube", AppLinks.unseen("YouTube", AppLinks.RESULTS))))
        assertEquals("One of the two switches stayed", 2, requests("turn on the dark theme and bold text here please", lines("click #90", "click #91"),
            done(display + theme.format("on") + bold.format("off"), "pressed", "pressed"), display + theme.format("off") + bold.format("off")))
        // Another page of Settings came from the first command, so it does not prove the second.
        assertEquals("A page after another", 2, requests("could you open the settings and show the wifi page",
            lines("open \"Settings\"", "settings wifi"), done(display, "opened Settings", "Requested settings wifi")))
        assertEquals("Not marked", 2, requests("could you turn on dark mode and make the volume 20",
            both.first to JSONObject(both.second.toString()).apply { remove("finishes") }, done(page(0), dark, quiet)))
    }

    // ---- a server that refuses the update ----

    private val payload = JSONObject(geminiRequest("rules", listOf(Turn(JSONObject("""{"role":"user","parts":[{"text":"go"}]}"""), null, "S", harder = true)),
        Agent.toolCatalog(), null, "gpt-6.1-terra", true, false, append = true))

    private fun attempts(server: FakeOpenAi, param: String?, send: () -> Unit): List<String> {
        val from = server.seen.size
        server.responses = { seen, out ->
            if ("configuration_update" in seen.body) FakeOpenAi.reply(out, FakeOpenAi.Answer(400,
                JSONObject().put("error", JSONObject().put("code", "x").put("param", param ?: JSONObject.NULL)).toString()))
            else FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message("ok")).toTypedArray())
        }
        send()
        return server.seen.drop(from).map { it.json.getJSONObject("reasoning").getString("effort") + if ("configuration_update" in it.body) "+" else "" }
    }

    @Test fun aRefusedUpdateFallsBackOnceToTheWholeRequestAndIsRemembered() {
        FakeOpenAi().use { server ->
            val index = ResponsesApi.encode(payload, "gpt-6.1-terra", true).getJSONArray("input").let { a -> (0 until a.length()).first { a.getJSONObject(it).getString("type") == "configuration_update" } }
            for (param in listOf("input[$index]", "input[$index].reasoning.effort", null)) {
                val plan = ChatGptPlan(object : PlanTokens {
                    override suspend fun access(stale: String?) = "T"
                    override fun report(problem: PlanProblem?, detail: String) = Unit
                }, true, mutableSetOf(), mutableSetOf(), mutableSetOf()) { true }
                val send = { kotlinx.coroutines.runBlocking { plan.complete(server.client, payload, "gpt-6.1-terra") }; Unit }
                assertEquals(param, listOf("low+", "medium"), attempts(server, param, send))
                assertEquals(param, listOf("medium"), attempts(server, param, send))
                ResponsesApi.fixedEffort.clear()
                val key = PlannerProvider("openai", Prefs.defaultEndpoint("openai"), "gpt-6.1-terra", true)
                val direct = { kotlinx.coroutines.runBlocking { key.exchange(server.client, payload, "key") }; Unit }
                assertEquals(param, listOf("low+", "medium"), attempts(server, param, direct))
                assertEquals(param, listOf("medium"), attempts(server, param, direct))
                ResponsesApi.fixedEffort.clear()
            }
            assertThrows(ResponsesError::class.java) {
                attempts(server, "input[0]") { kotlinx.coroutines.runBlocking {
                    PlannerProvider("openai", Prefs.defaultEndpoint("openai"), "gpt-6.1-terra", true).exchange(server.client, payload, "key") } }
            }
        }
    }

    @Test fun onlyAChatWithVisionOffersThePictureAndLiveAndPrivateToolsStayTheSame() {
        val policy = AssistancePolicy(guide = false, drawing = true, silent = false, remember = false)
        fun tool(list: JSONArray, name: String) = (0 until list.length()).map(list::getJSONObject).first { it.getString("name") == name }.toString()
        assertTrue("picture" in tool(policy.declarations(Agent.toolCatalog(), text = true, vision = true), "screen"))
        val plain = tool(Agent.toolCatalog(), "screen")
        assertEquals(plain, tool(policy.declarations(Agent.toolCatalog(), text = true, vision = false), "screen"))
        assertEquals(plain, tool(policy.declarations(Agent.toolCatalog(), text = false, vision = true), "screen"))
        assertEquals(plain, tool(ReadOnlyTools.declarations(Agent.toolCatalog()), "screen"))
        for (name in listOf("act", "settings")) {
            assertTrue(name, "finishes" in tool(policy.declarations(Agent.toolCatalog(), text = true, vision = true), name))
            assertEquals(name, tool(Agent.toolCatalog(), name), tool(policy.declarations(Agent.toolCatalog(), text = false, vision = true), name))
        }
    }
}
