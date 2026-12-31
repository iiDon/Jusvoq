package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. A reply is read from its first complete sentence, but only when the stream says that it is the final answer. */
class FirstSentenceTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    /** Reads 15 characters a second with the app's own [Reading]. It is busy from the first word to the last, like the phone. */
    private class Voice(val time: VirtualTime) : PartVoice {
        class Part(val at: Long, val text: String)
        val parts = mutableListOf<Part>()
        var stoppedAt = -1L
        var from = -1L
        var until = -1L
        var starts = 0
        var reading: Reading? = null
        var cut: (String) -> Unit = {}
        private val queue = ArrayDeque<Pair<String, String>>()
        private var talking = false
        val microphoneClosed get() = reading != null

        fun speak(text: String) { read(text, null) }
        override fun begin(key: Any, text: String) = read(text, key)
        override fun add(key: Any, text: String) { mine(key)?.let { say(it, text) } }
        override fun end(key: Any, rest: String) { mine(key)?.let { if (rest.isNotEmpty()) say(it, rest); it.end(); check(it) } }
        override fun stop(key: Any) { if (mine(key) != null) silence() }
        private fun mine(key: Any) = reading?.takeIf { it.key === key }

        private fun read(text: String, key: Any?) {
            queue.clear(); talking = false; starts++
            from = time.now
            val now = Reading("$starts", ReplySound { time.now }, key)
            reading = now
            say(now, text)
        }
        private fun say(r: Reading, text: String) { queue += r.next(text) to text; next(r) }
        private fun next(r: Reading) {
            if (talking || r !== reading) return
            val (id, text) = queue.removeFirstOrNull() ?: return
            talking = true
            parts += Part(time.now, text)
            time.later(text.length * 1000L / 15) { if (r === reading) { talking = false; r.read(id); check(r); next(r) } }
        }
        private fun check(r: Reading) { if (r.over && r === reading) { reading = null; until = time.now } }
        private fun silence() { reading = null; talking = false; queue.clear(); stoppedAt = time.now }
        /** The user talks over it or taps the island. */
        fun interrupt() { val r = reading ?: return; silence(); cut(r.text) }
        val all get() = parts.joinToString(" ") { it.text }
    }

    private class Rig(override val readOnly: Boolean = false, val quiet: Boolean = false, val silent: Boolean = false, private val search: Boolean = false,
        private val listening: Listening = Listening.NONE) : ChatHands, ChatModel {
        val time = VirtualTime()
        val voice = Voice(time)
        val requests = mutableListOf<List<Turn>>()
        val timings = RequestTimes()
        val ran = mutableListOf<String>()
        val saved = mutableListOf<Line>()
        /** What the server sends, one list for each request, and when. */
        val streams = ArrayDeque<List<Pair<Long, JSONObject?>>>()
        val ends = mutableListOf<Long>()
        val chat: Chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { saved += it }, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet get() = this@Rig.quiet
            override val silent get() = this@Rig.silent
            override val drawing = false
        }, voice::speak, {}, PendingEnd(), { time.now }, listening, timings, voice) {}

        init {
            voice.cut = chat::cutShort
            Call.access = SessionAccess(restrictedPackage = "app.one".takeIf { readOnly })
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun ask(text: String = "tell me about it", until: Long? = null) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
            time.run(until)
        }
        fun log() = saved.filter { !it.fromUser }.map { it.text }
        /** The conversation as the next request sends it. */
        fun history(): String { streams += answer("Ok."); ask("and then?"); return requests.last().joinToString("\n") { it.content.toString() } }

        override fun readOnlyGuard() = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall) = JSONObject().put("ok", true).also { ran += "${call.name} at ${time.now}" }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("not used")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns
            val reader = ResponsesReader(true, search, currentCoroutineContext()[LiveReply])
            for ((wait, event) in streams.removeFirst()) {
                delay(wait)
                if (event == null) throw ActionFailed("Provider connection interrupted")
                if (reader.accept(event)) break
            }
            ends += time.now
            return Turn(reader.result(), "fake")
        }
    }

    // ---- the stream ----

    private companion object {
        const val FIRST = 800L
        const val TOKEN = 1000L / 60
        const val THREE = "Your storage is nearly full because of old videos. The gallery alone takes most of the space on this phone. You can move them to a card or delete the ones you no longer need."

        fun event(type: String, index: Int) = JSONObject().put("type", "response.$type").put("output_index", index)
        fun message(text: String, phase: String?) = JSONObject().put("type", "message").put("role", "assistant").put("status", "completed")
            .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text))).apply { if (phase != null) put("phase", phase) }

        /** One message in tokens of four characters. [marked]: what its first event says. */
        fun say(text: String, phase: String? = "final_answer", index: Int = 0, marked: String? = phase, first: Long = FIRST): List<Pair<Long, JSONObject?>> =
            listOf(first to event("output_item.added", index).put("item", JSONObject().put("type", "message").put("role", "assistant").put("status", "in_progress")
                .put("content", JSONArray()).apply { if (marked != null) put("phase", marked) })) +
                text.chunked(4).map { TOKEN to event("output_text.delta", index).put("delta", it) } +
                (0L to event("output_item.done", index).put("item", message(text, phase)))

        fun call(index: Int): List<Pair<Long, JSONObject?>> {
            val item = JSONObject().put("type", "function_call").put("call_id", "c$index").put("name", "screen").put("arguments", "{}")
            return listOf(100L to event("output_item.added", index).put("item", item), 100L to event("output_item.done", index).put("item", item))
        }
        val completed = listOf<Pair<Long, JSONObject?>>(0L to JSONObject().put("type", "response.completed").put("response", JSONObject().put("status", "completed")))
        fun answer(text: String, phase: String? = "final_answer") = say(text, phase) + completed
    }

    private fun Rig.later() = assertTrue("read only when it was complete", voice.parts.all { it.at >= ends.last() })

    // ---- when it may start ----

    @Test fun theFirstSentenceIsReadWhileTheRestArrives() {
        val rig = Rig()
        rig.streams += answer(THREE)
        rig.ask()
        val voice = rig.voice
        assertTrue("${voice.from} ${rig.ends}", voice.from < rig.ends.single() - 400)
        assertEquals("Your storage is nearly full because of old videos.", voice.parts.first().text)
        assertEquals("every word once and in order", THREE, voice.all)
        assertEquals("one reading", 1, voice.starts)
        assertEquals(listOf(THREE), rig.log())
        assertEquals(THREE, Call.state.value.lines.last().text)
        assertEquals("the words end where the voice ends", voice.from + voice.parts.sumOf { it.text.length * 1000L / 15 }, voice.until)
    }

    @Test fun howMuchEarlierTheFirstWordComes() {
        val six = "$THREE Photos of the last year are safe in your cloud account. Apps you never open take a little space as well. After a restart the phone should feel faster again."
        val gains = listOf("Your storage is nearly full because of old videos.", THREE, six).map { text ->
            val rig = Rig()
            rig.streams += answer(text)
            rig.ask()
            assertEquals(text, rig.voice.all)
            rig.ends.single() - rig.voice.from
        }
        println("Simulated at 60 tokens/s, first word earlier by: 1 sentence ${gains[0]} ms, 3 sentences ${gains[1]} ms, 6 sentences ${gains[2]} ms")
        assertEquals("one sentence as today", 0L, gains[0])
        assertTrue("$gains", gains[1] > 400 && gains[2] > gains[1] + 400)
    }

    @Test fun withoutTheMarkFromTheStartNothingIsReadEarly() {
        for (stream in listOf(answer(THREE, null), say(THREE, "final_answer", marked = null) + completed, answer(THREE, "commentary"),
            say("I will look.", null) + say(THREE, index = 1) + completed)) {
            val rig = Rig()
            rig.streams += stream
            rig.ask()
            rig.later()
            assertEquals(1, rig.voice.parts.size)
        }
    }

    @Test fun wordsBeforeAToolCallAreNeverRead() {
        val rig = Rig()
        rig.streams += say("Done, it is on now. I also checked the rest for you.", "commentary") + call(1) + completed
        rig.streams += answer(THREE)
        rig.ask()
        assertEquals(THREE, rig.voice.all)
        val note = Rig()
        note.streams += say("One moment. I am looking it up.", "commentary") + say(THREE, index = 1) + completed
        note.ask()
        assertEquals("a note before the answer is left out", THREE, note.voice.all)
        assertTrue(note.voice.from < note.ends.last())
    }

    @Test fun aToolCallAfterTheMarkStopsTheVoiceAtOnce() {
        val rig = Rig()
        rig.streams += say(THREE) + call(1) + completed
        rig.streams += answer("It is done.")
        rig.ask()
        val added = FIRST + THREE.chunked(4).size * TOKEN + 100
        assertEquals(added, rig.voice.stoppedAt)
        assertTrue("nothing runs while it is read", rig.ran.single() == "screen at ${added + 100}")
        assertEquals("It is done.", rig.voice.parts.last().text)
        assertTrue(rig.log().single(), rig.log().single().run { Chat.BROKE in this && endsWith("It is done.") })
        val wrong = Rig()
        wrong.streams += say(THREE, "commentary", marked = "final_answer") + completed
        wrong.ask()
        assertTrue("another mark at the end", wrong.voice.stoppedAt > 0)
    }

    @Test fun quietSilentPrivateAndEarlyRepliesStayAsTheyWere() {
        for (rig in listOf(Rig(quiet = true), Rig(silent = true))) {
            rig.streams += answer(THREE)
            rig.ask()
            assertEquals(0, rig.voice.starts)
        }
        val private = Rig(readOnly = true)
        private.streams += answer(THREE)
        private.ask()
        private.later()
        val early = Rig()
        early.streams += answer(THREE)
        early.chat.prepare(Any(), "tell me about it")
        early.time.run(until = 900)
        early.ask()
        assertEquals("the early request was used", 1, early.requests.size)
        early.later()
    }

    @Test fun aSilentReplyIsNotRead() {
        val rig = Rig()
        rig.streams += answer("[silent] Nothing to say here. Really nothing.")
        rig.ask()
        assertEquals(0, rig.voice.starts)
        val late = Rig()
        late.streams += answer("That is done now. Nothing else is left. [silent]")
        late.ask()
        assertTrue("it stops where the word comes", late.voice.stoppedAt in 1..late.ends.single())
    }

    @Test fun whileTheUserMayStillTalkItWaits() {
        lateinit var rig: Rig
        val pause = object : Listening { override val mayGoOn get() = rig.time.now < 1_500 }
        rig = Rig(listening = pause)
        rig.streams += answer(THREE)
        rig.ask()
        assertTrue("${rig.voice.from}", rig.voice.from in 1_500L..1_520L)
        assertEquals(THREE, rig.voice.all)
    }

    // ---- when it must stop ----

    @Test fun aStreamThatBreaksOffIsNotKeptAsAComplete() {
        for (bad in listOf(null, JSONObject().put("type", "response.incomplete"), JSONObject().put("type", "response.failed"))) {
            val rig = Rig()
            rig.streams += say(THREE).dropLast(5) + (50L to bad)
            rig.ask()
            assertTrue(rig.voice.stoppedAt > 0)
            val log = rig.log().single()
            assertTrue(log, log.startsWith("Your storage is nearly full because of old videos.") && Chat.BROKE in log && "no longer need" !in log)
            assertTrue("the failure is still told", rig.voice.parts.last().text.startsWith("Could not finish"))
            assertTrue(Chat.BROKE in rig.history())
        }
    }

    @Test fun newWordsEndTheReplyAndItsRequest() {
        val rig = Rig()
        rig.streams += answer(THREE)
        rig.streams += answer("Then I will not.")
        val at = 1_200L
        rig.time.later(at) { rig.chat.ask("no, forget it, tell me about photos") }
        rig.ask()
        assertEquals(at, rig.voice.stoppedAt)
        assertEquals("the first stream was not waited for", 1, rig.ends.size)
        assertEquals(2, rig.requests.size)
        assertEquals("Then I will not.", rig.voice.parts.last().text)
        assertTrue("nothing more of it is read", rig.voice.parts.filter { it.at > at }.size == 1)
        val sent = rig.requests.last().joinToString("\n") { it.content.toString() }
        assertTrue("the model knows what was heard", "because of old videos.${Chat.CUT}" in sent && "no longer need" !in sent)
        assertTrue(rig.log().single(), rig.log().single().run { Chat.CUT in this && endsWith("Then I will not.") })
    }

    @Test fun aStopOrATouchEndsItAtOnce() {
        val rig = Rig()
        rig.streams += answer(THREE)
        rig.time.later(1_300) { rig.chat.stop() }
        rig.ask()
        assertEquals(1_300L, rig.voice.stoppedAt)
        assertTrue(rig.voice.parts.all { it.at < 1_300 })
        assertTrue(rig.log().single(), rig.log().single().endsWith(Chat.CUT))
        assertFalse(rig.voice.microphoneClosed)
    }

    /** A voice over it, a tap, a mute and a phone call all end in the same call from [SystemSpeech]. */
    @Test fun aVoiceTheUserStoppedReadsNothingMore() {
        val rig = Rig()
        rig.streams += answer(THREE)
        rig.time.later(1_300) { rig.voice.interrupt() }
        rig.ask()
        assertEquals(1, rig.voice.starts)
        assertTrue(rig.voice.parts.all { it.at < 1_300 })
        assertEquals("the whole reply stays readable", THREE, Call.state.value.lines.last().text)
        assertTrue("the model learns that it was stopped", THREE + Chat.CUT in rig.history())
        // Words that follow the interruption do not wait for the rest of the stream.
        val talks = Rig()
        talks.streams += answer("$THREE $THREE $THREE")
        talks.streams += answer("Sure.")
        talks.time.later(1_300) { talks.voice.interrupt() }
        talks.time.later(1_600) { talks.chat.ask("what about photos") }
        talks.ask()
        assertEquals(1, talks.ends.size)
        assertEquals("Sure.", talks.voice.parts.last().text)
        assertTrue(Chat.CUT in talks.requests.last().joinToString { it.content.toString() })
        // After the last word arrived it is today's case.
        val late = Rig()
        late.streams += answer(THREE)
        late.time.later(6_000) { late.voice.interrupt() }
        late.ask()
        assertTrue(THREE + Chat.CUT in late.history())
    }

    // ---- one reading ----

    @Test fun aLatePartIsWaitedForWithTheMicrophoneClosed() {
        val rig = Rig()
        val text = say(THREE)
        rig.streams += text.mapIndexed { i, (wait, event) -> (if (i == 16) 9_000L else wait) to event } + completed
        val open = mutableListOf<Long>()
        for (at in 1_200L..11_000L step 100) rig.time.later(at) { if (!rig.voice.microphoneClosed) open += at }
        rig.ask()
        assertEquals(1, rig.voice.starts)
        assertTrue("there was a gap", rig.voice.parts[1].at - rig.voice.parts[0].at > 5_000)
        assertEquals(emptyList<Long>(), open)
        assertEquals(THREE, rig.voice.all)
        assertFalse("open again after the last word", rig.voice.microphoneClosed)
    }

    @Test fun aReadingKnowsAllItsWordsAndEndsOnce() {
        val reading = Reading("7", ReplySound { 0 }, key = "a reply")
        val first = reading.next("One.")
        reading.read(first)
        assertFalse("more is on its way", reading.over)
        val second = reading.next("Two.")
        assertEquals("One. Two.", reading.text)
        assertTrue("the voice filter hears both", Interruptions.repeats("one two", reading.text))
        reading.end()
        assertFalse(reading.over)
        assertNull("another reading", reading.part("8.0"))
        assertEquals(1, reading.part(second))
        reading.read(second)
        assertTrue(reading.over)
        val refused = Reading("9", ReplySound { 0 }, key = "a reply")
        val heard = refused.next("One.")
        refused.read(refused.next("Two."))
        refused.end()
        assertFalse("the first part is still heard", refused.over)
        refused.read(heard)
        assertTrue(refused.over)
        assertFalse("a complete reply has nothing open", Reading("1", ReplySound { 0 }).open)
    }

    @Test fun theLoudnessOfEachPartIsFoundAtItsOwnTime() {
        var now = 0L
        val sound = ReplySound { now }
        fun pcm(level: Int, pieces: Int) = ByteArray(640 * 2 * pieces) { i -> if (i % 2 == 0) (level and 0xff).toByte() else (level shr 8).toByte() }
        sound.format(16_000, 1, 0)
        sound.add(pcm(1_000, 50))
        sound.reached(0, 0)
        sound.format(16_000, 1, 1)
        sound.add(pcm(4_000, 50))
        val quiet = sound.near(400)!!
        now = 5_000
        sound.reached(0, 1)
        assertTrue("the second part counts from its own start", sound.near(6_000)!! > quiet * 2)
    }

    @Test fun theSpeedPageCountsToTheFirstWord() {
        val rig = Rig()
        rig.streams += answer(THREE)
        rig.time.later(1_300) { rig.chat.replyHeard() }
        rig.ask()
        val times = rig.timings.list.value.single()
        assertEquals(rig.voice.from, times.replyStart)
        assertEquals(1_300L, times.replyHeard)
        assertEquals(1_300L, times.total)
        assertTrue(RequestTimesText.summary(times, true), RequestTimesText.summary(times, true).contains("Model ${RequestTimesText.seconds(rig.voice.from, true)}"))
    }

    // ---- where a sentence ends ----

    private fun parts(text: String, search: Boolean = false): List<String> {
        val said = mutableListOf<String>()
        val voice = object : PartVoice {
            override fun begin(key: Any, text: String) { said += text }
            override fun add(key: Any, text: String) { said += text }
            override fun end(key: Any, rest: String) { if (rest.isNotEmpty()) said += rest }
            override fun stop(key: Any) { said += "STOP" }
        }
        val live = LiveReply(voice, "[silent]", { true }) {}
        live.open(search)
        text.forEach { live.text(it.toString()) }
        val whole = Call.plain(if (search) WebSearch.spoken(text) else text)
        if (!live.finish(whole)) said += whole
        assertEquals("nothing is lost or repeated", whole, said.joinToString(" "))
        return said
    }

    @Test fun sentencesOfBothLanguages() {
        assertEquals(listOf("It is on.", "Is that ok?", "Great!", "Bye"), parts("It is on. Is that ok? Great! Bye"))
        assertEquals(listOf("شغلت الواي فاي.", "تبغى شي ثاني؟", "قل لي"), parts("شغلت الواي فاي. تبغى شي ثاني؟ قل لي"))
        assertEquals(listOf("First line", "Second line"), parts("First line\nSecond line"))
        assertEquals(listOf("He said \"yes.\"", "Then he left."), parts("He said \"yes.\" Then he left."))
        for (one in listOf("Only one sentence.", "Only one sentence.\n", "تم.", "no end at all")) assertEquals(1, parts(one).size)
    }

    @Test fun aFullStopInsideSomethingIsNoEnd() {
        for (text in listOf("It costs 3.50 riyals today", "Open settings.example.com/a.html now", "Dr. Ali is here", "Meet at 5 p.m. tomorrow", "د. علي موجود", "The U.S. store opens",
            "Wait... I see it", "Steps:\n1. Open it", "2. Second thing", "Use No. 5 here", "It is (see below. Really) fine", "السعر 3.5 ريال", "Use **bold. Text** here", "Type `a. b` there"))
            assertEquals(text, 1, parts(text).size)
        assertEquals(listOf("Do this:\n1. Open it.", "2. Press the button.").map(Call::plain), parts("Do this:\n1. Open it.\n2. Press the button."))
    }

    @Test fun marksOfSourcesAreCleanedAcrossParts() {
        val cite = "\uE200cite\uE202turn0search1\uE201"
        assertEquals(listOf("Rain is likely.", "Take a coat."), parts("Rain is likely. $cite Take a coat. $cite", search = true))
        assertEquals(listOf("Rain is likely.", "Take a coat."), parts("Rain is likely.$cite Take a coat.", search = true))
        assertEquals(listOf("Rain is likely.", "Take a coat."), parts("Rain is likely ([Site](https://a.example/x.html)). Take a coat.", search = true))
        assertEquals(listOf("Rain is likely.", "Take a coat."), parts("Rain is likely. Take a coat.\n\nSources:\n- [Site](https://a.example/x)\n- https://b.example", search = true))
        assertEquals(listOf("المطر متوقع.", "خذ معطف."), parts("المطر متوقع. خذ معطف.\nالمصادر:\n[موقع](https://a.example)", search = true))
        assertEquals("a tag is never cut in two", listOf("One.", "Two.", "Three. Four"), parts("One. <b title=\"Two. x\">Two. Three.</b> Four"))
    }

    // ---- the real transports ----

    @Test fun bothRoutesReadTheMarkFromTheWire() {
        val events = answer(THREE).mapNotNull { it.second }.toTypedArray()
        FakeOpenAi().use { openAi ->
            openAi.responses = { _, out -> FakeOpenAi.sse(out, *events) }
            openAi.socket = { peer -> while (peer.next() != null) peer.send(*events) }
            val tokens = object : PlanTokens {
                override suspend fun access(stale: String?) = "SYNTHETIC"
                override fun report(problem: PlanProblem?, detail: String) {}
            }
            val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            val socket = PlanSocket(openAi.client, tokens, scope, SocketRoute(), { 0L }).also { it.open() }
            runBlocking { withTimeout(10_000) { while (!socket.isOpen) delay(5) } }
            val payload = JSONObject(geminiRequest("rules", listOf(Turn(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "hi"))), null)),
                Agent.toolCatalog(), null, "gpt-6.1-terra", true, false, append = true))
            for (over in listOf(null, socket)) {
                val said = mutableListOf<String>()
                val voice = object : PartVoice {
                    override fun begin(key: Any, text: String) { said += text }
                    override fun add(key: Any, text: String) { said += text }
                    override fun end(key: Any, rest: String) { said += rest }
                    override fun stop(key: Any) { said += "STOP" }
                }
                val live = LiveReply(voice, "[silent]", { true }) {}
                val plan = ChatGptPlan(tokens, true, mutableSetOf(), mutableSetOf(), mutableSetOf()) { true }
                runBlocking { withTimeout(10_000) { withContext(live) { plan.complete(openAi.client, payload, "gpt-6.1-terra", socket = over) } } }
                live.finish(THREE)
                assertEquals(THREE, said.joinToString(" "))
                assertTrue(said.size >= 3)
            }
            assertEquals("one over each", 1, openAi.to(OpenAiAuth.RESPONSES).size)
            socket.close()
        }
    }
}
