package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.math.ln
import kotlin.random.Random

/** Issue #75. A television or a family in the room, and the user's own requests between them. */
class RoomTalkTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private val room = listOf("good evening and welcome to the news", "واعلنت الوزارة اليوم عن فتح باب التسجيل", "he passes to the left and shoots", "درجات الحرارة تصل الى خمس واربعين درجة",
        "we'll be right back after the break", "وين رحت امس ما شفتك", "the president said on Tuesday", "تمريرة رائعة والكرة في المرمى", "honey have you seen my keys", "العشا جاهز تعالوا",
        "the storm will reach the coast tomorrow", "نلتقي بعد الفاصل", "did you lock the door", "ياخي والله ما دريت انك جاي", "prices are down fifty percent today only")

    // ---- twenty minutes ----

    private enum class Who { ROOM, USER, LOCAL }
    private class Result(var sent: Double = 0.0, var users: Int = 0, var held: Int = 0, var acts: Int = 0, var waits: Int = 0, var told: Int = 0)

    private class World(seed: Int) {
        val random = Random(seed)
        fun between(a: Double, b: Double) = random.nextDouble(a, b)
        fun talk(perMinute: Double, from: Double, to: Double) = buildList { var t = from; while (true) { t -= ln(1 - random.nextDouble()) * 60 / perMinute; if (t >= to) break; add(t to Who.ROOM) } }
        fun asks(a: Double, b: Double) = buildList { var t = between(5.0, a); while (t < END) { add(t to if (random.nextDouble() < 0.35) Who.LOCAL else Who.USER); t += between(a, b) } }
        fun family() = buildList { var t = 0.0; while (t < END) { val long = between(30.0, 180.0); addAll(talk(8.0, t, minOf(END, t + long))); t += long + between(20.0, 180.0) } }
        fun aside() = buildList { addAll(asks(30.0, 90.0)); var t = 60.0; while (t < END) { val n = random.nextInt(2, 6); repeat(n) { add(t + it * 5 to Who.ROOM) }; add(t + n * 5 + 6 to Who.USER); t += between(120.0, 240.0) } }
    }

    /**
     * Twenty minutes. The model is silent for 93 % of the room's sentences and wrongly for 5 % of the user's. [far]: how loud the room is
     * compared with the user. Six of ten users who were not heard say it again, the others tap the island.
     */
    private fun live(seed: Int, guarded: Boolean, far: Double, events: World.() -> List<Pair<Double, Who>>): Result {
        val world = World(seed)
        val random = world.random
        fun gauss(): Double = kotlin.math.sqrt(-2 * ln(1 - random.nextDouble())) * kotlin.math.cos(2 * Math.PI * random.nextDouble())
        var clock = 0L
        val talk = RoomTalk { clock }
        val out = Result()
        class Event(val at: Double, val who: Who, val text: String, val again: Boolean = false)
        val queue = java.util.PriorityQueue<Event>(compareBy { it.at })
        world.events().forEach { (t, who) -> queue += Event(t, who, List(6) { "w${random.nextInt()}" }.joinToString(" ")) }
        while (true) {
            val e = queue.poll() ?: break
            clock = (e.at * 1000).toLong()
            val loud = 3000 * kotlin.math.exp(0.35 * gauss()) * if (e.who == Who.ROOM) far else 1.0
            if (e.who == Who.LOCAL) { talk.attention(loud); continue }
            if (e.who == Who.USER && !e.again) out.users++
            if (guarded && !talk.pass(e.text, loud)) {
                if (e.who == Who.USER) {
                    out.held++
                    if (random.nextDouble() < 0.4) talk.attention()
                    queue += Event(e.at + world.between(4.0, 9.0), e.who, e.text, again = true)
                }
                continue
            }
            // Six of ten sentences had an early request that the final words could not use.
            out.sent += 1 + if (!guarded || talk.early) 0.6 else 0.0
            if (random.nextDouble() < if (e.who == Who.ROOM) 0.93 else 0.05) { if (talk.silent(loud)) out.told++ } else { if (e.who == Who.ROOM) out.acts++; talk.answered(loud, asks = false) }
        }
        return out
    }

    @Test fun whatItSavesAndWhatItCosts() {
        val scenes = linkedMapOf<String, World.() -> List<Pair<Double, Who>>>(
            "TV, nobody asks" to { talk(12.0, 0.0, END) }, "TV and the user" to { talk(12.0, 0.0, END) + asks(40.0, 120.0) },
            "Family and the user" to { family() + asks(40.0, 120.0) }, "The user alone, with pauses" to { asks(20.0, 90.0) }, "The user, who also talks to somebody" to { aside() })
        println("Room: | scene | requests a minute | wrong answers or actions | the user must repeat: room a third as loud | as loud | told |")
        for ((name, events) in scenes) {
            fun run(guarded: Boolean, far: Double) = (1..300).map { live(it, guarded, far, events) }
            fun rate(all: List<Result>) = all.sumOf { it.sent } / all.size / 20
            fun held(all: List<Result>) = 100.0 * all.sumOf { it.held } / maxOf(1, all.sumOf { it.users })
            fun acts(all: List<Result>) = all.sumOf { it.acts }.toDouble() / all.size
            val (before, after, beside) = Triple(run(false, 0.37), run(true, 0.37), run(true, 1.0))
            println("Room: | $name | %.1f → %.1f | %.1f → %.1f | %.1f %% | %.1f %% | %.1f |".format(java.util.Locale.ROOT, rate(before), rate(after), acts(before), acts(after), held(after), held(beside), after.sumOf { it.told }.toDouble() / after.size))
            if (name.startsWith("TV")) assertTrue(name, rate(after) * 3 < rate(before) && acts(after) * 3 < acts(before))
            if (name.startsWith("The user")) assertTrue("$name ${held(after)}", held(after) < 1.0 && held(beside) < 2.0)
            assertTrue("$name ${held(after)}", held(after) < 25.0)
        }
    }

    // ---- the rules ----

    private var clock = 0L
    private val talk = RoomTalk { clock }
    private fun silence(times: Int, every: Long = 5_000) = (1..times).map { clock += every; talk.silent(null) }

    @Test fun sixSilentAnswersInARowBeginTheWaitAndItIsToldOnce() {
        assertTrue(talk.early)
        silence(2)
        assertFalse("no early requests after two", talk.early)
        assertEquals(listOf(false, false, false, true), silence(4))
        clock += 5_000
        assertFalse(talk.pass("واعلنت الوزارة اليوم عن فتح باب التسجيل", null))
        talk.attention()
        assertTrue(talk.early && talk.pass("واعلنت الوزارة اليوم عن فتح باب التسجيل", null))
        assertEquals("a known room needs three, and the user knows", listOf(false, false, false), silence(3))
        clock += 5_000
        assertFalse(talk.pass("درجات الحرارة تصل الى خمس واربعين درجة", null))
    }

    @Test fun silentAnswersFarApartOrBetweenRealOnesMeanNothing() {
        assertTrue(silence(30, every = 30_000).none { it })
        talk.attention()
        repeat(10) { silence(5, every = 1_000); talk.answered(null, asks = false) }
        assertTrue(talk.pass("anything at all", null))
    }

    private fun waiting() = silence(6).also { assertTrue(it.last()); clock += 5_000 }

    @Test fun whoSaysItAgainOrSpeaksAfterAPauseIsHeard() {
        waiting()
        assertFalse(talk.pass("who won the match yesterday", null))
        clock += 4_000
        assertFalse(talk.pass("good evening and welcome to the news", null))
        clock += 4_000
        assertTrue(talk.pass("who won the match yesterday evening", null))
        talk.silent(null)
        clock += 5_000
        assertFalse("still waiting until there is a real answer", talk.pass("he passes to the left and shoots", null))
        clock += RoomTalk.QUIET_MS + 1
        assertTrue("the television may be off", talk.pass("he passes to the left and shoots", null))
        talk.answered(null, asks = false)
        clock += 1_000
        assertTrue(talk.pass("good evening and welcome to the news", null))
    }

    @Test fun whileItWaitsTheLoudnessTellsTheUserFromTheRoom() {
        fun hear(user: Double, other: Double): RoomTalk {
            val talk = RoomTalk { clock }
            repeat(3) { clock += 20_000; talk.answered(user, asks = false) }
            repeat(6) { clock += 5_000; talk.silent(other) }
            clock += 5_000
            return talk
        }
        val far = hear(3000.0, 1000.0)
        assertFalse(far.pass("one two three four", 1200.0))
        assertTrue(far.pass("five six seven eight", 2500.0))
        assertFalse("its own microphone", far.pass("nine ten eleven twelve", null))
        val beside = hear(2000.0, 1800.0)
        for (loud in listOf(1800.0, 2000.0, 6000.0)) assertFalse("no clear difference", beside.pass("a$loud b$loud c$loud", loud))
        val unknown = RoomTalk { clock }.also { t -> repeat(6) { clock += 5_000; t.silent(1000.0) } }
        assertFalse("nobody knows the user yet", unknown.pass("one two three four", 9000.0))
        // Never alone: a soft sentence passes while nothing says that there is a room.
        val quiet = RoomTalk { clock }.also { t -> repeat(5) { t.answered(3000.0, asks = false) } }
        assertTrue(quiet.pass("anything", 200.0))
        assertTrue("by its name", far.pass("Jusvoq what is this", 100.0))
    }

    /** Measured on a device: words of the television in the same sentence made the user softer. */
    @Test fun aUserWhoTalksOverTheTelevisionIsStillLouderThanIt() {
        repeat(2) { talk.answered(1_750.0, asks = false) }
        val room = listOf(633.0, 762.0, 673.0, 662.0, 690.0, 682.0)
        for (loud in room) { clock += 5_000; talk.silent(loud) }
        for (loud in listOf(1_107.0, 1_060.0, 1_020.0)) { clock += 3_000; assertTrue("$loud", talk.pass("sentence number $loud", loud)) }
        for ((text, loud) in listOf("heavy rain tonight" to 853.0, "trains were late" to 762.0)) { clock += 3_000; assertFalse(text, talk.pass(text, loud)) }
    }

    @Test fun whileJusvoqWaitsForAnAnswerNothingIsHeldBack() {
        silence(5)
        talk.answered(null, asks = true)
        assertTrue(silence(6, every = 4_000).none { it })
        assertTrue(talk.pass("the blue one", null))
    }

    // ---- the chat around it ----

    private class Rig(override val readOnly: Boolean = false, override val silent: Boolean = false) : ChatHands, ChatModel, ChatSettings {
        override val guide = false
        override val english = true
        override val quiet = false
        override val drawing = false
        val time = VirtualTime()
        val sent = mutableListOf<String>()
        val said = mutableListOf<String>()
        val ran = mutableListOf<String>()
        var answer = "[silent]"
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, this, { said += it }, {}, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }
        val shown get() = Call.state.value.lines.map { it.text }
        fun hear(text: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
            time.run(time.now + 5_000)
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override fun answer(question: PhoneQuestion, english: Boolean) = "It's 5 PM."
        override suspend fun run(call: ToolCall): JSONObject = error("not used")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            actionBatch(listOf(attempt.line), screen = null) { beforeDispatch(); ran += attempt.line; "done" }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            sent += turns.last().content.getJSONArray("parts").getJSONObject(0).optString("text")
            delay(1000)
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", answer))), "fake")
        }
    }

    @Test fun aTelevisionSendsSixSentencesAndThenNothing() {
        for (private in listOf(false, true)) {
            val rig = Rig(readOnly = private)
            room.forEach(rig::hear)
            assertEquals("$private", 6, rig.sent.size)
            assertEquals("told once", 1, rig.shown.count { it == RoomTalk.WAITS.en })
            assertEquals("and never read aloud", 0, rig.said.size)
        }
    }

    private fun Rig.hold() { for (text in room.take(6)) hear(text); assertEquals(6, sent.size); assertTrue(RoomTalk.WAITS.en in shown) }

    @Test fun heldSentencesAreNeitherSentNorShown() {
        for (private in listOf(false, true)) {
            val rig = Rig(readOnly = private)
            rig.hold()
            val before = rig.shown
            rig.hear("honey have you seen my keys")
            rig.hear("نلتقي بعد الفاصل")
            assertEquals(6, rig.sent.size)
            assertEquals(before, rig.shown)
            rig.hear("honey have you seen my keys")
            assertEquals("said again", 7, rig.sent.size)
        }
    }

    @Test fun localRequestsTypingAndATapBringEverythingBack() {
        val ways = listOf<Rig.() -> Unit>({ hear("go back") }, { hear("what time is it") }, { chat.ask("hello there"); time.run(time.now + 5_000) }, { chat.attention() }, { hear("stop") })
        for ((i, way) in ways.withIndex()) {
            val rig = Rig()
            rig.hold()
            rig.way()
            val before = rig.sent.size
            rig.hear("who won the match yesterday")
            assertEquals("way $i", before + 1, rig.sent.size)
        }
        val rig = Rig()
        rig.hold()
        rig.hear("go back")
        assertEquals("and the phone did it", listOf("press back"), rig.ran)
    }

    @Test fun aRequestSaidAgainIsSentAndItsAnswerEndsTheWait() {
        val rig = Rig()
        rig.hold()
        rig.answer = "Two new messages."
        rig.hear("can you read my last message")
        assertEquals("not heard", 6, rig.sent.size)
        rig.hear("read my last message")
        assertEquals(listOf("Two new messages."), rig.said)
        rig.hear("who won the match yesterday")
        assertEquals(8, rig.sent.size)
    }

    @Test fun aCorrectionWhileATaskRunsIsNeverHeld() {
        val rig = Rig()
        rig.hold()
        rig.chat.ask("tell me a story")
        rig.time.run(rig.time.now + 200)
        assertTrue(rig.chat.busy)
        rig.hear("no the other one")
        assertTrue("no the other one" in rig.sent)
    }

    @Test fun aSessionWithoutRepliesIsNeverJudged() {
        val rig = Rig(silent = true)
        room.forEach(rig::hear)
        assertEquals(room.size, rig.sent.size)
    }

    @Test fun afterTwoSilentAnswersNoEarlyRequestIsMade() {
        val rig = Rig()
        rig.chat.prepare(Any(), "find the cheapest flight")
        rig.time.run(rig.time.now + 5_000)
        assertEquals(1, rig.sent.size)
        rig.chat.dropEarly()
        repeat(2) { rig.hear(room[it]) }
        rig.chat.prepare(Any(), "find the cheapest flight to Jeddah")
        rig.time.run(rig.time.now + 5_000)
        assertEquals(3, rig.sent.size)
    }

    private companion object { const val END = 1200.0 }
}
