package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Two or three local requests in one sentence, and a short one that adds to the one before. The sentences themselves are in [SentenceCorpusTest]. */
class JoinedRequestTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
    }

    private val whatsApp = "open \"com.whatsapp\""

    private inner class Rig(private val english: Boolean = true, guide: Boolean = false, override val readOnly: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = ArrayList<String>()
        val requests = ArrayList<String>()
        val said = ArrayList<String>()
        val saved = ArrayList<Line>()
        val errors = HashMap<String, String>()
        var offline = false
        var talking = false
        var onRun: (String) -> Unit = {}
        override val appNames = AppNames(listOf("WhatsApp" to "com.whatsapp", "YouTube" to AppLinks.YOUTUBE, "Spotify" to AppLinks.SPOTIFY))
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { saved += it }, object : ChatSettings {
            override val guide = guide
            override val english = this@Rig.english
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, {}, PendingEnd(), { time.now }, object : Listening {
            override val goesOn get() = talking
        }) {}

        fun ask(text: String) = apply { chat.ask(text); time.run() }

        private fun receipt(line: String) = when {
            line.startsWith("switch ") -> line.split(' ').let { (_, key, state) -> Ways.receipt(key, "", if (state.all(Char::isDigit)) "$state%" else state) }
            line.startsWith("open ") -> "opened " + appNames.let { if ("whatsapp" in line) "WhatsApp" else "YouTube" }
            line.startsWith("volume ") -> "media volume is ${line.substringAfter(' ')}%"
            line == "torch on" -> DeviceActions.TORCH_ON
            line == "torch off" -> DeviceActions.TORCH_OFF
            line == "media pause" -> DeviceActions.PAUSED
            else -> "done"
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit) = actionBatch(listOf(attempt.line), screen = null) {
            beforeDispatch()
            assertFalse("One command at a time", '\n' in attempt.line)
            ran += attempt.line
            onRun(attempt.line)
            delay(1_000)
            errors[attempt.line]?.let { why -> throw ActionFailed(why) }
            receipt(attempt.line)
        }
        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject = error("no tool expected")
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            if (offline) error("offline")
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "from the model"))), "fake")
        }
    }

    // ---- one sentence ----

    @Test fun everyPartRunsInOrderAndIsNamed() {
        fun check(words: String, ran: List<String>, says: String, english: Boolean = true) {
            val rig = Rig(english).ask(words)
            assertEquals(words, ran, rig.ran)
            assertEquals(words, listOf(says), rig.said)
            assertEquals(words, 0, rig.requests.size)
        }
        check("turn off Wi-Fi and open WhatsApp", listOf("switch wifi off", whatsApp), "Wi-Fi is off. Opened WhatsApp. Chat models need internet to answer.")
        check("شغل الوضع الداكن وخل الصوت 20", listOf("switch dark_mode on", "volume 20"), "شغلت الوضع الداكن. الصوت 20%.", english = false)
        check("طف الواي فاي والبلوتوث", listOf("switch wifi off", "switch bluetooth off"), "طفيت الواي فاي. طفيت البلوتوث. ${Ways.NET.ar}", english = false)
        check("open WhatsApp and turn on the flashlight", listOf("torch on", whatsApp), "Flashlight on. Opened WhatsApp.")
        check("turn off Wi-Fi and turn on mobile data", listOf("switch wifi off", "switch mobile_data on"), "Wi-Fi is off. Mobile data is on.")
        check("turn on dark mode and open battery settings", listOf("switch dark_mode on", "settings battery"), "Dark mode is on. Here is the settings page.")
    }

    @Test fun nothingRunsUnlessEveryPartIsUnderstood() {
        for (words in listOf("turn off Wi-Fi and text Sara", "turn off Wi-Fi and Bluetooth at midnight", "open WhatsApp and YouTube", "turn on Wi-Fi and turn it off",
            "open WhatsApp then turn off Wi-Fi", "turn off Wi-Fi and Bluetooth and location and dark mode", "is Wi-Fi on and Bluetooth off?")) {
            val rig = Rig().ask(words)
            assertEquals(words, emptyList<String>(), rig.ran)
            assertEquals(words, 1, rig.requests.size)
        }
        for (rig in listOf(Rig(guide = true), Rig(readOnly = true))) {
            rig.ask("turn off Wi-Fi and Bluetooth")
            assertEquals(emptyList<String>(), rig.ran)
            assertEquals(1, rig.requests.size)
        }
    }

    @Test fun aFailedPartStopsTheRestAndTheModelHearsTheTruth() {
        val rig = Rig().apply { errors["switch bluetooth off"] = "${HandedOver.START} No switch there." }.ask("turn off Wi-Fi, Bluetooth and location")
        assertEquals(listOf("switch wifi off", "switch bluetooth off"), rig.ran)
        val sent = rig.requests.single()
        for (part in listOf("already ran 'switch wifi off'", "(wifi is off)", "'switch bluetooth off' did not work", "No switch there", "Not run yet: 'switch location off'", "Do not repeat that"))
            assertTrue("$part in $sent", part in sent.replace("\\\"", "'"))
        assertEquals(listOf("from the model"), rig.said)
        // Wi-Fi is off now, so perhaps no model can be reached.
        val alone = Rig().apply { offline = true; errors["switch bluetooth off"] = "x" }.ask("turn off Wi-Fi and Bluetooth")
        assertEquals(1, alone.said.size)
        assertTrue(alone.said[0], alone.said[0].startsWith("Wi-Fi is off. "))
        val first = Rig().apply { errors["switch wifi off"] = "x" }.ask("turn off Wi-Fi and Bluetooth")
        assertTrue("has done nothing yet" in first.requests.single() && first.ran.size == 1)
    }

    @Test fun whatOnlyTheUserCanSolveNeedsNoModel() {
        val rig = Rig().apply { errors["switch bluetooth off"] = PhoneControl.LOCKED }.ask("turn off Wi-Fi and Bluetooth")
        assertEquals(0, rig.requests.size)
        assertEquals(listOf("Wi-Fi is off. Unlock the phone first."), rig.said)
    }

    @Test fun aCorrectionOrStopBetweenThePartsEndsIt() {
        val rig = Rig()
        rig.onRun = { rig.onRun = {}; rig.time.later(500) { rig.chat.ask("no, leave bluetooth on") } }
        rig.ask("turn off Wi-Fi and Bluetooth")
        assertEquals(listOf("switch wifi off"), rig.ran)
        assertEquals(1, rig.requests.size)
        assertTrue("switch wifi off: wifi is off" in rig.requests[0] && "switch bluetooth off: not run" in rig.requests[0])
        val stopped = Rig()
        stopped.onRun = { stopped.time.later(500) { stopped.chat.ask("stop") } }
        stopped.ask("turn off Wi-Fi and Bluetooth")
        assertEquals(listOf("switch wifi off"), stopped.ran)
        assertEquals(0, stopped.requests.size)
        // While the user is still talking the next part waits.
        val waits = Rig()
        waits.onRun = { waits.onRun = {}; waits.talking = true; waits.time.later(3_000) { waits.chat.ask("لا خله"); waits.talking = false } }
        waits.ask("turn off Wi-Fi and Bluetooth")
        assertEquals(listOf("switch wifi off"), waits.ran)
    }

    // ---- a sentence that goes on ----

    @Test fun aShortSentenceAddsToTheRequestBeforeIt() {
        for ((first, more, line) in listOf(Triple("طف الواي فاي", "والبلوتوث", "switch bluetooth off"), Triple("turn on Wi-Fi", "and Bluetooth", "switch bluetooth on"),
            Triple("طف الواي فاي", "وافتح الواتساب", whatsApp), Triple("turn on the flashlight", "and open WhatsApp", whatsApp), Triple("شغل الكشاف", "وخل الصوت 20", "volume 20"),
            Triple("شغل الواي فاي", "كمان البلوتوث", "switch bluetooth on"), Triple("open WhatsApp", "and open YouTube", "open \"${AppLinks.YOUTUBE}\""))) {
            // While the first still runs, right after it, and a little later.
            for (at in listOf(300L, 1_200L, 5_000L)) {
                val rig = Rig()
                rig.onRun = { rig.onRun = {}; rig.time.later(at) { rig.chat.ask(more) } }
                rig.ask(first)
                assertEquals("$first … $more at $at", 2, rig.ran.size)
                assertEquals("$first … $more at $at", line, rig.ran[1])
                assertEquals("$first … $more at $at", 0, rig.requests.size)
            }
        }
    }

    @Test fun additionsGoOnFromEachOther() {
        val rig = Rig().ask("turn off Wi-Fi and Bluetooth").ask("and location").ask("and the flashlight")
        assertEquals(listOf("switch wifi off", "switch bluetooth off", "switch location off", "torch off"), rig.ran)
        assertEquals(0, rig.requests.size)
        val two = Rig().ask("turn on Wi-Fi").ask("and Bluetooth and open WhatsApp")
        assertEquals(listOf("switch wifi on", "switch bluetooth on", whatsApp), two.ran)
    }

    @Test fun anAdditionInDoubtIsForTheModel() {
        fun model(why: String, first: String, more: String, wait: Long = 0, set: Rig.() -> Unit = {}) {
            val rig = Rig().apply(set).ask(first)
            val before = rig.ran.size
            rig.time.later(wait) { rig.chat.ask(more) }
            rig.time.run()
            assertEquals(why, before, rig.ran.size)
            assertEquals(why, 1, rig.requests.size)
        }
        model("Too late", "turn off Wi-Fi", "and Bluetooth", 7_000)
        model("The opposite", "turn off Wi-Fi", "and turn on Wi-Fi")
        model("Unknown", "طف الواي فاي", "والثلاجة")
        model("A condition", "طف الواي فاي", "والبلوتوث اذا نمت")
        model("No verb to share", "open WhatsApp", "and Bluetooth")
        model("The music of that app", "افتح سبوتيفاي", "وشغل الموسيقى")
        model("A question", "turn off Wi-Fi", "and Bluetooth?")
    }

    @Test fun withoutARequestBeforeItTheModelDecides() {
        val rig = Rig().ask("والبلوتوث")
        assertEquals(0, rig.ran.size)
        assertEquals(1, rig.requests.size)
        // Something else in between.
        val between = Rig().ask("turn off Wi-Fi").ask("what is on the screen").ask("and Bluetooth")
        assertEquals(1, between.ran.size)
    }

    @Test fun whatIsAddedToAFailedRequestIsNotRunByItself() {
        val rig = Rig().apply { errors["switch wifi off"] = PhoneControl.LOCKED }
        rig.onRun = { rig.onRun = {}; rig.time.later(300) { rig.chat.ask("and Bluetooth") } }
        rig.ask("turn off Wi-Fi")
        assertEquals(listOf("switch wifi off"), rig.ran)
        assertEquals("The model knows what failed", 1, rig.requests.size)
        assertTrue(PhoneControl.LOCKED in rig.requests[0] && "and Bluetooth" in rig.requests[0])
        // When the model takes over, it gets the addition with the request.
        val over = Rig().apply { errors["switch wifi off"] = "${HandedOver.START} No switch." }
        over.onRun = { over.onRun = {}; over.time.later(300) { over.chat.ask("and Bluetooth") } }
        over.ask("turn off Wi-Fi")
        assertEquals(1, over.requests.size)
        assertTrue("and Bluetooth" in over.requests[0] && "No switch" in over.requests[0])
    }

    @Test fun aRealCorrectionStillEndsARunningRequest() {
        val rig = Rig()
        rig.onRun = { rig.onRun = {}; rig.time.later(300) { rig.chat.ask("and Bluetooth"); rig.chat.ask("no wait, leave them on") } }
        rig.ask("turn off Wi-Fi")
        assertEquals(listOf("switch wifi off"), rig.ran)
        assertEquals(1, rig.requests.size)
        assertTrue("and Bluetooth" in rig.requests[0] && "leave them on" in rig.requests[0])
    }

    // ---- when the sentence ends ----

    @Test fun aJoinedSentenceEndsLikeItsLastPart() {
        val apps = AppNames(listOf("WhatsApp" to "com.whatsapp"))
        fun after(words: String) = SentenceEnd.after(words, apps)
        for (words in listOf("طف الواي فاي والبلوتوث", "turn off Wi-Fi and Bluetooth", "turn off Wi-Fi and open WhatsApp")) assertEquals(words, SentenceEnd.COMPLETE, after(words))
        for (words in listOf("شغل الوضع الداكن وخل الصوت عشرين", "شغل الواي فاي وارفع الصوت", "turn on dark mode and set the volume to 20")) assertEquals(words, SentenceEnd.SETTLED, after(words))
        for (words in listOf("طف الواي فاي و", "طف الواي فاي وطف", "turn off Wi-Fi and", "turn off Wi-Fi and open", "طف الواي فاي وبعدين")) assertEquals(words, SentenceEnd.OPEN, after(words))
        val rig = Rig().ask("طف الواي فاي")
        assertEquals("An addition is as complete as its whole sentence", SentenceEnd.COMPLETE, rig.chat.silenceAfter("والبلوتوث"))
        assertEquals(SentenceEnd.OPEN, Rig().chat.silenceAfter("والبلوتوث"))
    }

    @Test fun partsNeverHoldMoreThanOneMeaning() {
        assertNull(QuickRequest.command("turn off wifi and turn off wifi", false))
        assertEquals("switch wifi off\nswitch bluetooth off", QuickRequest.command("turn off wifi and bluetooth", false))
        assertNull("guide", QuickRequest.command("turn off wifi and bluetooth", true))
        // Long speech is not searched for parts.
        assertNull(QuickRequest.command("و ".repeat(60) + "طف الواي فاي", false))
    }
}
