package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. Calls and WhatsApp chats by contact name. Every contact and number here is made up. */
class ContactRequestTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Book(
        val people: List<PhoneEntry>, override val allowed: Boolean = true, override val whatsApp: Boolean = true,
        val country: String? = "+966", val fails: Boolean = false,
    ) : PhoneBook {
        var reads = 0
        var onRead = {}
        override suspend fun entries(): List<PhoneEntry> {
            reads++
            onRead()
            if (fails) throw SecurityException("no access")
            return people
        }
        override fun emergency(number: String) = number == "5550000911"
        override fun international(number: String) =
            if (number.startsWith("+")) number else country?.let { it + number.removePrefix("0") }
    }

    private fun entry(id: Long, name: String, number: String, normalized: String? = null, mobile: Boolean = false, default: Boolean = false) =
        PhoneEntry(id, name, number, normalized, mobile, default)

    private val people = listOf(
        entry(1, "محمد العتيبي", "050 000 0001", "+966500000001"), entry(2, "أحمد سالم", "0500000002"),
        entry(3, "أحمد خالد", "0500000003"), entry(4, "أمي ❤️", "0500000004"), entry(5, "Mohammed Ali", "+966 50-000-0005"),
        entry(6, "أبو فهد الحربي", "0500000006"), entry(7, "Sara", "0500000007"), entry(8, "Sara Smith", "0500000008"),
        entry(9, "Dr. Omar", "0500000009"), entry(10, "فاطمة", "٠٥٠٠٠٠٠٠١٠"), entry(11, "علي", "0500000011"),
        entry(12, "Police", "999"), entry(13, "Rescue", "5550000911"), entry(14, "Code", "*#06#"), entry(15, "Desk", "0110000000,12"),
        entry(16, "Twin", "0500000016"), entry(17, "Twin", "0500000017"), entry(18, "وليد", "0500000018"),
    )

    private fun request(text: String) = SpeechDraft.Prepared(text).contact
    private fun find(text: String, book: Book = Book(people)): Command? = runBlocking { ContactLookup.command(requireNotNull(request(text)) { text }, book) }
    private fun dial(number: String) = Command("dial", text = number)
    private fun chat(number: String) = Command("chat", text = number)

    // ---- the words ----

    @Test fun wholeSentencesNameOnePerson() {
        for ((text, name) in mapOf(
            "اتصل على محمد" to "محمد", "اتّصل على محمد." to "محمد", "اتصل لي على محمد" to "محمد", "دق على أمي" to "امي",
            "اتصل بمحمد" to "محمد", "اتصل ب محمد" to "محمد", "اتصل بأحمد خالد" to "احمد خالد", "اتصل على علي" to "علي",
            "لو سمحت اتصل على فاطمة" to "فاطمه", "اتصل على محمد لو سمحت" to "محمد", "اتصل على محمد وليد" to "محمد وليد",
            "Call Mohammed" to "mohammed", "please call Mohammed!" to "mohammed", "call Mohammed Ali, please" to "mohammed ali",
        )) request(text).let { assertEquals(text, name to false, it?.name to it?.chat) }
        for ((text, name) in mapOf(
            "افتح محادثة محمد في الواتساب" to "محمد", "افتح لي محادثة محمد علي في الواتساب" to "محمد علي", "افتح محادثة محمد على الواتساب" to "محمد",
            "افتح محادثة محمد بالواتساب" to "محمد", "افتح شات أمي في واتساب" to "امي", "افتح محادثتي مع محمد في الواتساب" to "محمد",
            "افتح محادثة الواتساب مع محمد" to "محمد", "Open my WhatsApp chat with Mohammed" to "mohammed",
            "open the chat with Mohammed Ali on WhatsApp" to "mohammed ali", "please open WhatsApp conversation with Sara" to "sara",
        )) request(text).let { assertEquals(text, name to true, it?.name to it?.chat) }
    }

    @Test fun longerUnclearAndNumberedRequestsGoToTheModel() {
        for (text in listOf(
            "اتصل على محمد وقل له إني بتأخر", "اتصل على محمد وقله يجي", "اتصل على محمد وارسل له رسالة", "اتصل على محمد ثم أحمد", "اتصل على محمد أو أحمد",
            "call Mohammed and tell him I'm late", "call Mohammed then Ahmed", "call Mohammed on WhatsApp", "اتصل على محمد في الواتساب", "اتصل على محمد واتساب",
            "اتصل على 911", "اتصل على ٩١١", "call 911", "call nine one one", "اتصل على تسعة واحد واحد", "اتصل على 0500000001", "call Mohammed 2",
            "اتصل على محمد لا قصدي أحمد", "اتصل على محمد، لا، أحمد", "اتصل على محمد لا أحمد", "call Mohammed no Ahmed", "call Mohammed, no, I meant Ahmed",
            "كلم محمد", "اتصل", "اتصل على", "اتصل بي", "اتصل به", "call", "call me", "call him back", "call an ambulance", "call Mohammed?", "اتصل على محمد؟",
            "لا تتصل على محمد", "don't call Mohammed", "how do I call Mohammed", "وين رقم محمد", "call Mohammed\ncall Ahmed, Sara",
            "افتح محادثة محمد", "افتح محادثة محمد علي الواتساب", "افتح محادثة محمد في الواتساب وارسل له مرحبا", "افتح محادثة محمد في الواتساب لا أحمد",
            "افتح محادثة محمد في تيليجرام", "open my WhatsApp chat with Mohammed and say hi", "open my chat with Mohammed", "open WhatsApp chat",
        )) assertNull(text, request(text))
    }

    @Test fun pausesAndCorrectionCuesNeverRun() {
        for (text in listOf("اتصل على محمد…", "اتصل على محمد...", "اتصل على محمد لا قصدي", "اتصل على محمد، لا، قصدي…", "call Mohammed..",
            "call Mohammed, no, I meant", "افتح محادثة محمد في الواتساب لا قصدي", "open my WhatsApp chat with Mohammed…")) {
            val request = SpeechDraft.Prepared(text)
            assertNull(text, request.contact)
            assertTrue(text, request.unfinished)
        }
        val draft = SpeechDraft { 0L }
        draft.partial("اتصل على محمد")
        assertEquals("سارة", "ساره", ContactRequest.fold("سارة"))
        assertEquals("ساره", draft.finish("اتصل على سارة")?.request?.contact?.name)
    }

    @Test fun otherShortcutsKeepTheirMeaning() {
        for (text in listOf("افتح واتساب", "open settings", "وقف", "again", "كم الساعة", "حط مؤقت 5 دقايق")) assertNull(text, request(text))
    }

    @Test fun theModelCannotWriteTheseCommands() {
        for (line in listOf("dial 0500000001", "chat 966500000001", "dial \"محمد\"")) assertThrows(line, BadLine::class.java) { Lines.parse(line) }
        val guide = AssistancePolicy(guide = true, drawing = true, silent = false, remember = false)
        for (command in listOf(dial("1"), chat("1"))) assertNotNull(guide.refusal(command))
    }

    // ---- the contact ----

    @Test fun oneExactNameGivesItsNumber() {
        for ((text, number) in mapOf(
            "اتصل على محمد العتيبي" to "0500000001", "اتصل على محمد" to "0500000001", "اتصل على احمد سالم" to "0500000002",
            "دق على أمي" to "0500000004", "call Mohammed" to "+966500000005", "call mohammed ali" to "+966500000005",
            "اتصل على ابو فهد" to "0500000006", "call Sara" to "0500000007", "اتصل على فاطمه" to "0500000010", "اتصل على علي" to "0500000011",
        )) assertEquals(text, dial(number), find(text))
        assertEquals(chat("966500000001"), find("افتح محادثة محمد في الواتساب"))
        assertEquals(chat("966500000005"), find("open my WhatsApp chat with Mohammed"))
    }

    @Test fun anyDoubtGoesToTheModel() {
        for (text in listOf("اتصل على أحمد", "call Twin", "اتصل على العتيبي", "اتصل على محم", "اتصل على سعد", "call Smith", "اتصل على ابو",
            "call dr", "call Omar", "call Police", "call Rescue", "call Code", "call Desk", "call Moh")) assertNull(text, find(text))
    }

    @Test fun severalNumbersNeedADefaultOrOneMobile() {
        fun pick(vararg numbers: PhoneEntry) = find("call Huda", Book(numbers.toList()))?.text
        val home = entry(1, "Huda", "0110000001")
        val mobile = entry(1, "Huda", "0500000001", mobile = true)
        val second = entry(1, "Huda", "0500000002", mobile = true)
        assertEquals("0500000001", pick(home, mobile))
        assertNull(pick(mobile, second))
        assertNull(pick(home, entry(1, "Huda", "0110000002")))
        assertEquals("0110000002", pick(mobile, second, entry(1, "Huda", "0110000002", default = true)))
        assertNull(pick(entry(1, "Huda", "0110000001", default = true), entry(1, "Huda", "0110000002", default = true)))
        assertEquals("the same number saved by two apps", "0500000001",
            pick(entry(1, "Huda", "0500000001", "+966500000001"), entry(1, "Huda", "+966 50 000 0001", "+966500000001")))
    }

    @Test fun whatsAppNeedsTheAppAndACertainCountry() {
        val text = "افتح محادثة أحمد سالم في الواتساب"
        assertEquals(chat("966500000002"), find(text))
        assertNull(find(text, Book(people, country = null)))
        assertEquals("an international number needs no country", chat("966500000005"),
            find("open WhatsApp chat with Mohammed", Book(people, country = null)))
        assertNull("Android read another country into it", find("افتح محادثة محمد في الواتساب", Book(people, country = "+971")))
        val absent = Book(people, whatsApp = false)
        assertNull(find(text, absent))
        assertEquals(0, absent.reads)
    }

    @Test fun aMissingPermissionOrAFailedReadGoesToTheModel() {
        val denied = Book(people, allowed = false)
        assertNull(find("اتصل على محمد", denied))
        assertEquals("never read", 0, denied.reads)
        assertNull(find("اتصل على محمد", Book(people, fails = true)))
    }

    // ---- the conversation ----

    private class Rig(val book: Book, override val readOnly: Boolean = false, guide: Boolean = false, quiet: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val ran = mutableListOf<Command>()
        val requests = mutableListOf<String>()
        val said = mutableListOf<String>()
        val traces = mutableListOf<String>()
        val memory = mutableListOf<Line>()
        var error: String? = null
        var locked = false
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { memory += it }, object : ChatSettings {
            override val guide = guide
            override val english = true
            override val quiet = quiet
            override val silent = false
            override val drawing = false
        }, { said += it }, { traces += it }, PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun ask(text: String) { chat.ask(text); time.run() }
        fun final(text: String) {
            chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
            time.run()
        }

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject = error("no tool expected")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("no shortcut expected")
        override suspend fun reach(request: ContactRequest, beforeDispatch: () -> Unit): Boolean {
            if (locked) throw ActionFailed(PhoneControl.LOCKED)
            val command = ContactLookup.command(request, book) ?: return false
            beforeDispatch()
            error?.let { throw ActionFailed(it) }
            ran += command
            return true
        }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += system + turns.joinToString("\n") { it.content.toString() + it.observation }
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "from the model"))), "fake")
        }

        /** Everything that outlives the request or leaves the phone. */
        fun kept() = (requests + said + traces + memory.map { it.text } + Call.state.value.lines.map { it.text }).joinToString("\n")
    }

    @Test fun aCallIsPreparedWithoutAModelAndLeavesNoNumberBehind() {
        for (words in listOf("اتصل على محمد", "Call Mohammed")) {
            val rig = Rig(Book(people))
            rig.final(words)
            assertEquals(words, "dial", rig.ran.single().verb)
            assertEquals(words, 0, rig.requests.size)
            assertEquals(listOf("The number is ready. Press the call button to call."), rig.said)
            rig.ask("what did you do?")
            val sent = rig.requests.single()
            assertTrue(sent, "number filled in, not called" in sent && words in sent)
            for (secret in listOf("50000000", "العتيبي", "ali")) assertFalse("$words: $secret", secret in rig.kept())
        }
    }

    @Test fun aChatOpensQuietlyAndSendsNothing() {
        val rig = Rig(Book(people))
        rig.final("افتح محادثة محمد في الواتساب")
        assertEquals(chat("966500000001"), rig.ran.single())
        assertEquals("the chat itself is the answer", emptyList<String>(), rig.said)
        rig.ask("شكرا")
        assertTrue("nothing sent" in rig.requests.single())
        assertFalse("50000000" in rig.kept())
    }

    @Test fun theModelTakesOverOnceWhenThePhoneCannotDecide() {
        for ((words, book) in listOf("اتصل على أحمد" to Book(people), "اتصل على سعد" to Book(people), "اتصل على محمد" to Book(people, allowed = false),
            "اتصل على محمد وقل له إني بتأخر" to Book(people), "اتصل على محمد لا قصدي أحمد" to Book(people), "اتصل على 911" to Book(people))) {
            val rig = Rig(book)
            rig.final(words)
            assertEquals(words, emptyList<Command>(), rig.ran)
            assertEquals(words, 1, rig.requests.size)
            assertFalse(words, "50000000" in rig.kept())
        }
    }

    @Test fun longerAndPausedRequestsNeverReadTheContacts() {
        for (words in listOf("اتصل على محمد وقل له إني بتأخر", "اتصل على محمد لا قصدي أحمد", "اتصل على محمد…", "اتصل على محمد لا قصدي", "اتصل على 911", "كم الساعة")) {
            val book = Book(people)
            Rig(book).final(words)
            assertEquals(words, 0, book.reads)
        }
    }

    @Test fun aCorrectionDuringTheLookupStopsTheFirstPerson() {
        val book = Book(people)
        val rig = Rig(book)
        book.onRead = { book.onRead = {}; rig.chat.ask("لا قصدي أحمد خالد") }
        rig.final("اتصل على محمد")
        assertEquals(emptyList<Command>(), rig.ran)
        assertEquals("the model reads the correction", 1, rig.requests.size)
        book.onRead = { rig.chat.stop() }
        rig.ask("اتصل على محمد")
        assertEquals("a stop ends it too", emptyList<Command>(), rig.ran)
    }

    @Test fun guideReadOnlyAndLockedSessionsBehaveLikeOtherShortcuts() {
        for (make in listOf<(Book) -> Rig>({ Rig(it, guide = true) }, { Rig(it, readOnly = true) })) {
            val book = Book(people)
            val rig = make(book)
            rig.ask("اتصل على محمد")
            assertEquals(emptyList<Command>(), rig.ran)
            assertEquals(0, book.reads)
            assertEquals(1, rig.requests.size)
        }
        val book = Book(people)
        val rig = Rig(book).also { it.locked = true }
        rig.ask("اتصل على محمد")
        assertEquals(listOf("Unlock the phone first."), rig.said)
        assertEquals(0, book.reads + rig.requests.size)
    }

    @Test fun aFailedStepIsReportedAndNotRepeatedByTheModel() {
        val rig = Rig(Book(people))
        rig.error = "Requested the dialer, but it did not come to the foreground."
        rig.ask("اتصل على محمد")
        assertEquals(listOf("I couldn't confirm that the app opened."), rig.said)
        assertEquals(0, rig.requests.size)
    }

    @Test fun partialWordsReadNothingAndSendNothing() {
        val book = Book(people)
        val rig = Rig(book)
        for (words in listOf("اتصل على محمد", "اتصل على محمد و", "call Moh", "call Mohammed an", "افتح محادثة محمد", "افتح محادثة محمد في", "افتح محادثة محمد في الوا",
            "open my chat with Moh", "open my WhatsApp chat", "open my WhatsApp chat with Mohammed")) rig.chat.prepare(Any(), words)
        rig.time.run()
        assertEquals(0, book.reads + rig.requests.size)
        rig.chat.prepare(Any(), "اتصل على محمد وقل له اني بتاخر")
        rig.time.run()
        assertEquals("a longer request is prepared as before", 1, rig.requests.size)
    }
}
