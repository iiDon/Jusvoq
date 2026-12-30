package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. The real [Chat] loop: local requests, their short replies, and what a follow-up can see. */
class InstantChatTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Rig(override val readOnly: Boolean = false, guide: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val said = mutableListOf<String>()
        val memory = mutableListOf<Line>()
        val results = mutableMapOf<String, String>()
        var error: String? = null
        override val appNames = AppNames(listOf("WhatsApp" to "com.whatsapp", "Telegram" to "org.telegram.messenger",
            "YouTube" to AppLinks.YOUTUBE, "Maps" to AppLinks.MAPS))
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { memory += it }, object : ChatSettings {
            override val guide = guide
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, {}, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun ask(text: String) { chat.ask(text); time.run() }
        /** The timing report is taken here, because it writes to Android's log. */
        fun final(text: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
            time.run()
        }

        override fun readOnlyGuard(): ReadOnlyTurn? =
            if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject = error("no tool expected")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            actionBatch(listOf(attempt.line), screen = null) {
                beforeDispatch()
                ran += attempt.line
                error?.let { why -> throw ActionFailed(why) }
                results[attempt.line] ?: "done"
            }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "from the model"))), "fake")
        }
    }

    private val openWhatsApp = "open \"com.whatsapp\""

    @Test fun anAppOpensWithoutAModelAndGoBackFollows() {
        for (words in listOf("افتح واتساب", "Open WhatsApp")) {
            val rig = Rig()
            rig.results[openWhatsApp] = "opened WhatsApp"
            rig.final(words)
            rig.ask("ارجع")
            assertEquals(listOf(openWhatsApp, "press back"), rig.ran)
            assertEquals(0, rig.requests.size)
            assertEquals("the app itself is the answer", emptyList<String>(), rig.said)
            assertEquals("(done)", rig.memory[1].text)
            // A later question still knows what happened, in order.
            rig.ask("what did you open?")
            val sent = rig.requests.single()
            assertTrue(sent.indexOf(words) in 0 until sent.indexOf("opened WhatsApp"))
            assertTrue(sent.indexOf("opened WhatsApp") < sent.indexOf("press back: performed"))
        }
    }

    @Test fun deviceChangesAreConfirmedInOneShortSentence() {
        val rig = Rig()
        rig.results["torch on"] = DeviceActions.TORCH_ON
        rig.ask("شغل الكشاف")
        assertEquals(listOf("Flashlight on."), rig.said)
        assertEquals("Flashlight on.", Call.state.value.lines.last().text)
        assertEquals("Flashlight on.", rig.memory.last().text)
        rig.error = DeviceActions.TORCH_BUSY
        rig.ask("طف الكشاف")
        assertEquals("Another app is using the camera, so the flashlight is busy.", rig.said.last())
        assertEquals(0, rig.requests.size)
        rig.ask("why?")
        assertTrue("torch off: blocked or unverified (${DeviceActions.TORCH_BUSY})" in rig.requests.single())
    }

    @Test fun aSearchOrRouteRunsInOneStepAndSaysOnlyWhatIsOpen() {
        val search = "search \"${AppLinks.YOUTUBE}\" \"سورة الكهف\""
        for ((words, line, receipt, reply) in listOf(
            listOf("ابحث في يوتيوب عن سورة الكهف", search, AppLinks.results("YouTube"), "Results are open in YouTube."),
            listOf("شغل سورة الكهف في يوتيوب", search, AppLinks.results("YouTube"), "Results are open in YouTube."),
            listOf("navigate to Riyadh Park", "route \"Riyadh Park\"", AppLinks.directions("Maps"), "Directions are open in Maps. Start when you're ready."),
        )) {
            val rig = Rig()
            rig.results[line] = receipt
            rig.chat.prepare(Any(), words)
            rig.final(words)
            assertEquals(words, listOf(line), rig.ran)
            assertEquals(words, listOf(reply), rig.said)
            assertEquals(words, 0, rig.requests.size)
        }
        val rig = Rig()
        rig.error = "Maps ${AppLinks.NOT_IN_FRONT}. Inspect the screen"
        rig.ask("navigate to Riyadh Park")
        assertEquals(listOf("I couldn't confirm that it opened."), rig.said)
        rig.ask("ابحث في يوتيوب عن سورة الكهف وارسلها لمحمد")
        assertEquals("a second task needs the model", 1, rig.requests.size)
    }

    @Test fun correctionsAndLongerRequestsNeverRunTheFirstApp() {
        for (words in listOf("افتح واتساب لا قصدي تيليجرام", "افتح واتساب وارسل لمحمد")) {
            val rig = Rig()
            rig.final(words)
            assertEquals(words, emptyList<String>(), rig.ran)
            assertEquals(words, 1, rig.requests.size)
        }
        for (words in listOf("افتح واتساب لا قصدي", "افتح واتساب…")) {
            val rig = Rig()
            rig.final(words)
            assertEquals(words, emptyList<String>(), rig.ran)
            assertEquals(words, 0, rig.requests.size)
            assertEquals(words, listOf("What would you like me to do?"), rig.said)
        }
    }

    @Test fun guideReadOnlyAndRestrictedSessionsNeverTakeTheLocalRoute() {
        for (words in listOf("افتح واتساب", "شغل الكشاف", "ارفع الصوت", "pause the music", "open notifications",
            "ابحث في يوتيوب عن سورة الكهف", "navigate to Riyadh Park", "وين أقرب صيدلية")) {
            for (rig in listOf(Rig(guide = true), Rig(readOnly = true))) {
                rig.ask(words)
                assertEquals(words, emptyList<String>(), rig.ran)
                assertEquals(words, 1, rig.requests.size)
            }
        }
        // Agent and PhoneControl refuse every command in these sessions, and the model is not offered act.
        for (access in listOf(SessionAccess(preview = true), SessionAccess(restrictedPackage = "app.one"))) assertTrue(access.readOnly)
        assertFalse(ReadOnlyTools.allowed("act"))
    }

    @Test fun partialWordsPrepareNothingForALocalRequest() {
        val rig = Rig()
        for (words in listOf("افتح واتساب", "شغل الكشاف", "open WhatsApp")) rig.chat.prepare(Any(), words)
        rig.time.run()
        assertEquals(emptyList<String>(), rig.ran)
        assertEquals("nothing is sent for a request the phone handles itself", 0, rig.requests.size)
    }
}
