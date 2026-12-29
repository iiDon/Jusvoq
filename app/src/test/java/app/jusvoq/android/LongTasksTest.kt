package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Issue #10. Long tasks of a Gemini Live call on the user's ChatGPT plan. */
class LongTasksTest {
    private val openAi = FakeOpenAi()
    @After fun close() = openAi.close()

    private val reports = CopyOnWriteArrayList<PlanProblem?>()
    private var signedOut = false
    private val plan = ChatGptPlan(object : PlanTokens {
        override suspend fun access(stale: String?) = if (signedOut) throw PlanFailed(PlanProblem.SignInAgain) else "TOKEN"
        override fun report(problem: PlanProblem?, detail: String) { reports += problem }
    }, vision = true) { true }

    private val ran = CopyOnWriteArrayList<String>()
    private val said = listOf("لا تختار أي رحلة بعد 6 مساءً", "Book the cheapest one for سارة")

    private suspend fun task(
        http: OkHttpClient = openAi.client, words: List<String> = said, jpeg: String? = "JPEG", onRun: suspend (Command) -> Unit = {},
    ) = PlannerLoop({ context, picture ->
        val payload = singleRequest("rules", context, picture, "low", json = false);
        { onText -> plan.complete(http, JSONObject(payload), "gpt-6.1-terra", onText = onText) }
    }).run("Book a flight", { words }, "Flights, Mail", look = { "#1 button Search" to jpeg }, run = { command, _ ->
        onRun(command)
        "${command.verb} ${command.text}".trim().also(ran::add)
    })

    private suspend fun note(block: suspend () -> String) = delegatedNote(1, {}, CHATGPT_FAILED, block)
    private fun lines(text: String) { openAi.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.message(text)).toTypedArray()) } }
    private fun refuse(status: Int, code: String) {
        openAi.responses = { _, out -> FakeOpenAi.reply(out, FakeOpenAi.Answer(status, """{"error":{"code":"$code","message":"private words"}}""")) }
    }

    // ---- the setting ----

    @Test fun oldAndUnknownProfilesStayWithGemini() {
        val old = Profile("mine", "ملفي", planner = "my-planner").toJson()
        old.remove("longTasks")
        old.remove("longTaskModel")
        assertEquals(Profile("mine", "ملفي", planner = "my-planner"), Profile.fromJson(old))
        for (value in listOf("claude", "ChatGPT", "", 7, JSONObject.NULL)) {
            assertEquals(LongTasks.Gemini, Profile.fromJson(JSONObject(old.toString()).put("longTasks", value)).longTasks)
        }
        val chosen = Profile("mine", "ملفي", longTasks = LongTasks.ChatGpt, longTaskModel = "gpt-x")
        assertEquals(chosen, Profile.fromJson(JSONObject(chosen.toJson().toString())))
    }

    @Test fun onlyGeminiLiveProfilesThatActCanUseThePlan() {
        val on = Profile("everyday", longTasks = LongTasks.ChatGpt)
        assertTrue(on.longTasksOnChatGpt)
        assertFalse(Profile("everyday").longTasksOnChatGpt)
        for (other in listOf(on.copy(guide = true), on.copy(text = true), on.copy(provider = CHATGPT), on.copy(provider = "openai"))) {
            assertFalse(other.longTasksOnChatGpt)
        }
    }

    @Test fun onlyTheBuiltInModelAdaptsToTheAccount() {
        val models = listOf(ModelChoice("x-large", "X"), ModelChoice("gpt-6.2-sol", "Sol"))
        val on = Profile("everyday", longTasks = LongTasks.ChatGpt)
        val adapted = on.withAvailableDefaults(models)
        assertEquals(on.copy(longTaskModel = "gpt-6.2-sol"), adapted)
        assertEquals(on.copy(longTaskModel = "mine"), on.copy(longTaskModel = "mine").withAvailableDefaults(models))
        assertEquals(Profile("everyday"), Profile("everyday").withAvailableDefaults(models))
    }

    @Test fun theExtraAdviceIsOnlyInALiveCallWithTheOptionOn() {
        val mode = AssistancePolicy(guide = false, drawing = true, silent = false, remember = false)
        fun prompt(channel: AssistantInstructions.Channel, on: Boolean) = AssistantInstructions.build(mode, channel, true, true, true, on)
        val live = AssistantInstructions.Channel.LIVE
        assertTrue("three or more steps" in prompt(live, true))
        assertEquals(AssistantInstructions.build(mode, live, true, true, true), prompt(live, false))
        assertFalse("three or more steps" in prompt(live, false))
        assertFalse("three or more steps" in prompt(AssistantInstructions.Channel.PLANNER, true))
    }

    // ---- what the planner gets ----

    @Test fun thePlannerGetsTheLastUserWordsVerbatimAndNothingElseFromTheCall() {
        val lines = listOf(Line(true, "too old"), Line(true, "one"), Line(false, "MODEL WORDS"), Line(true, "two"), Line(true, " "),
            Line(true, "x".repeat(400)), Line(true, "احجز لسارة قبل 6، وليس مع \"نجمة\"" + "ي".repeat(400)))
        val words = userWords(lines)
        assertEquals(listOf("one", "two", "x".repeat(300), lines.last().text), words)
        assertTrue(userWords(listOf(Line(false, "MODEL WORDS"))).isEmpty())
    }

    @Test fun oneStreamedRequestCarriesTheTaskWordsScreenAndPicture() = runBlocking {
        lines("click #1\ndone \"booked\"")
        assertEquals("booked", task())
        val body = openAi.to(OpenAiAuth.RESPONSES).single().json
        assertTrue(body.getBoolean("stream"))
        assertFalse(body.getBoolean("store"))
        val content = body.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        val text = (0 until content.length()).map(content::getJSONObject).single { it.getString("type") == "input_text" }.getString("text")
        assertTrue("Task: Book a flight\n" in text)
        assertTrue(PlannerLoop.USER_WORDS + JSONArray(said) in text)
        assertTrue("#1 button Search" in text)
        assertTrue("input_image" in content.toString())
        assertEquals(listOf<PlanProblem?>(null), reports.toList())
        lines("done \"ok\"")
        task(jpeg = null, words = emptyList())
        val second = openAi.to(OpenAiAuth.RESPONSES).last().body
        assertFalse("input_image" in second || "own words" in second)
    }

    @Test fun commandsRunWhileThePlanIsStillWriting() = runBlocking {
        val ranFirst = CompletableDeferred<Unit>()
        openAi.responses = { _, out ->
            val text = "open \"Mail\"\ndone \"ok\""
            FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "open \"Mail\"\n"))
            // The reply ends only after the first command ran.
            runBlocking { withTimeout(5000) { ranFirst.await() } }
            FakeOpenAi.event(out, FakeOpenAi.delta(0, "done \"ok\""))
            FakeOpenAi.event(out, FakeOpenAi.done(0, FakeOpenAi.message(text)))
            FakeOpenAi.event(out, FakeOpenAi.completed())
        }
        assertEquals("ok", task { ranFirst.complete(Unit) })
    }

    // ---- when the plan cannot answer ----

    @Test fun everyPlanFailureEndsTheTaskWithItsReasonAndNoOtherProvider() = runBlocking {
        fun check(note: String, problem: PlanProblem) {
            assertTrue(note, note.startsWith("[note] Delegated task #1 ended (failed): ${problem.said.en}"))
            assertTrue(note.endsWith(CHATGPT_FAILED))
            assertFalse("private words" in note)
            assertEquals(problem, reports.last())
        }
        refuse(429, "subscription_sharing_usage_limit_exceeded")
        check(note { task() }, PlanProblem.UsageLimit)
        assertTrue(PlanProblem.UsageLimit.usage)
        refuse(404, "model_not_found")
        check(note { task() }, PlanProblem.Model)
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("no route") }.build()
        check(note { task(offline) }, PlanProblem.Offline)
        assertEquals(2, openAi.seen.size)
        signedOut = true
        check(note { task() }, PlanProblem.SignInAgain)
        assertEquals("a signed-out plan sends nothing", 2, openAi.seen.size)
        assertTrue(ran.isEmpty())
    }

    @Test fun aLimitInTheMiddleOfATaskNamesWhatWasDone() = runBlocking {
        lines("click #1\n")
        val note = note {
            task { refuse(429, "subscription_sharing_usage_limit_exceeded") }
        }
        assertEquals(listOf("click"), ran.map { it.substringBefore(' ') })
        assertTrue(note, "do not repeat" in note && "click" in note.substringAfter("do not repeat"))
    }

    // ---- one driver ----

    @Test fun theLiveModelCannotUseThePhoneBetweenTwoPlannerSteps() = runBlocking {
        var planning = false
        val phone = PhoneTurn { planning }
        val order = mutableListOf<String>()
        val liveDone = CompletableDeferred<Unit>()
        val live = launch { phone.live { order += "live"; liveDone.await(); order += "live ends" } }
        yield()
        planning = true
        val release = CompletableDeferred<Unit>()
        val task = launch { phone.delegated { order += "task"; release.await() } }
        yield()
        assertEquals(listOf("live"), order) // the task waits for the running tool
        liveDone.complete(Unit)
        live.join()
        yield()
        assertEquals(listOf("live", "live ends", "task"), order)
        val refused = runCatching { phone.live { order += "never" } }.exceptionOrNull()
        assertEquals(PhoneTurn.TAKEN, refused?.message)
        // After a stop the live model gets the phone as soon as the task lets go.
        planning = false
        val next = async { phone.live { order += "after stop" } }
        task.cancelAndJoin()
        withTimeout(2000) { next.await() }
        assertEquals("after stop", order.last())
        assertFalse(listOf("screen", "check", "say", "task").any { it in PhoneTurn.TOOLS })
    }

    @Test fun stoppingATaskClosesTheRequestAndRunsNothingMore() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        openAi.responses = { _, out ->
            FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"), FakeOpenAi.delta(0, "click #1\n"))
            runBlocking { started.await() }
            try {
                while (true) { FakeOpenAi.event(out, FakeOpenAi.delta(0, "click #1\n")); Thread.sleep(5) }
            } catch (_: IOException) { closed.complete(Unit) }
        }
        val job = launch(Dispatchers.Default) { task { started.complete(Unit); CompletableDeferred<Unit>().await() } }
        withTimeout(5000) { started.await() }
        job.cancelAndJoin()
        withTimeout(5000) { closed.await() }
        assertTrue(ran.isEmpty())
    }

    // ---- stop and correction by voice ----

    @Test fun stopWordsAndCorrectionsInterruptAndOrdinaryTalkDoesNot() {
        for (text in listOf("Stop", "stop.", "Stop that please", "please stop", "Cancel it", "No, the other one", "no, I meant Ahmed", "I mean the second",
            "wait", "Wait...", "وقف", "وقّف!", "أوقف المهمة", "توقف", "لا، الثاني", "لا قصدي أحمد", "قصدي الأحمر", "لحظة", "خلاص", "لا تكمل", "ألغِ المهمة"))
            assertTrue(text, QuickRequest.interrupts(text))
        for (text in listOf("", "now", "note", "stopped", "How long will it take?", "thanks", "wait for the page to load", "لازم", "لا بأس", "كم باقي؟",
            "What is the bus stop called?", "وقفة", "شكرًا", "meanwhile tell me a joke"))
            assertFalse(text, QuickRequest.interrupts(text))
    }

    @Test fun onlyWordsSpokenAfterTheRequestStopTheTask() {
        var now = 10_000L
        val voice = TaskVoice { now }
        // The request itself starts with a stop word, and its last piece arrives after the task began.
        assertFalse(voice.heard("Stop the alarm", planning = false))
        voice.delegated()
        assertFalse(voice.heard(" and cancel the timer", planning = true))
        voice.sentenceEnded()
        assertFalse(voice.heard("How", planning = true))
        assertFalse(voice.heard(" long?", planning = true))
        now += 2000 // a pause starts a new sentence even when the model said nothing
        assertTrue(voice.heard("Stop", planning = true))
        voice.sentenceEnded()
        assertFalse("nothing runs", voice.heard("Stop", planning = false))

        // The whole transcript of the request can come after the tool call.
        voice.sentenceEnded()
        now += 5000
        voice.delegated()
        now += 300
        assertFalse(voice.heard("Cancel my 3 pm meeting", planning = true))
        voice.sentenceEnded()
        assertTrue(voice.heard("لا، قصدي", planning = true))
    }

    @Test fun theLiveModelHearsAboutAStopOnceAndOnlyAfterItAnswered() {
        val voice = TaskVoice { 0 }
        assertFalse(voice.noteDue())
        voice.stopped()
        assertFalse(voice.noteDue())
        voice.modelAnswered()
        assertTrue(voice.noteDue())
        assertFalse(voice.noteDue())
        voice.stopped()
        voice.settled() // the model called task stop itself
        voice.modelAnswered()
        assertFalse(voice.noteDue())
    }
}
