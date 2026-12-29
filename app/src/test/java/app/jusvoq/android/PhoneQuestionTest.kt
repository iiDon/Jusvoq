package app.jusvoq.android

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. Questions the phone answers itself, and the many that belong to the model. */
class PhoneQuestionTest {
    private class Facts(
        override val now: ZonedDateTime = at(15, 5),
        override val battery: PhoneFacts.Battery? = PhoneFacts.Battery(64, PhoneFacts.Power.NONE),
        override val volume: Int = 40,
    ) : PhoneFacts

    private companion object {
        fun at(hour: Int, minute: Int = 0, year: Int = 2026, month: Int = 12, day: Int = 29): ZonedDateTime =
            ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneId.of("Asia/Riyadh"))
    }

    private fun question(text: String) = SpeechDraft.Prepared(text).question
    private fun ar(q: PhoneQuestion, facts: PhoneFacts = Facts()) = InstantAnswer.say(q, facts, english = false)
    private fun en(q: PhoneQuestion, facts: PhoneFacts = Facts()) = InstantAnswer.say(q, facts, english = true)

    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    // ---- which sentences ----

    @Test fun wholeQuestionsAreRecognized() {
        for ((expected, texts) in mapOf(
            PhoneQuestion.TIME to listOf("كم الساعة؟", "كم الساعة", "كم الساعه الحين؟", "الساعة كم", "كم الوقت؟", "وش الوقت", "لو سمحت كم الساعة؟",
                "كم الساعة لو سمحت؟", "قول لي كم الساعة", "What time is it?", "what's the time", "What’s the time right now?", "tell me the time, please"),
            PhoneQuestion.DATE to listOf("وش اليوم؟", "كم التاريخ؟", "كم تاريخ اليوم", "أي يوم اليوم؟", "كم التاريخ الميلادي؟", "What day is it?",
                "What's the date today?", "what is today's date", "What day is today?"),
            PhoneQuestion.HIJRI to listOf("كم التاريخ الهجري؟", "كم التاريخ بالهجري", "كم اليوم هجري؟", "وش التاريخ الهجري اليوم؟",
                "What's the Hijri date?", "what is today's Islamic date", "what is the date in Hijri"),
            PhoneQuestion.BATTERY to listOf("كم البطارية؟", "كم باقي بطارية؟", "كم باقي في البطارية", "كم نسبة البطارية؟", "كم بطارية الجوال؟",
                "كم شحن الجوال؟", "What's my battery level?", "How much battery is left?", "how much battery do I have left", "battery level"),
            PhoneQuestion.CHARGING to listOf("هل الجوال يشحن؟", "هل الجوال يشحن", "الجوال يشحن؟", "هل البطارية تشحن الحين؟", "Is my phone charging?",
                "is the battery still charging"),
            PhoneQuestion.VOLUME to listOf("كم الصوت؟", "كم مستوى الصوت", "الصوت كم؟", "كم صوت الجوال؟", "What's the volume?", "what is the volume level"),
        )) for (text in texts) {
            assertEquals(text, expected, question(text))
            val request = SpeechDraft.Prepared(text)
            assertNull("$text is not an action", request.command)
            assertFalse(text, request.stop || request.unfinished || request.repeat || request.pausedQuestion)
        }
    }

    @Test fun everythingElseGoesToTheModel() {
        for (text in listOf(
            "كم الساعة في لندن", "كم الساعة في لندن؟", "كم الساعة بكرة", "كم الساعة 7", "كم الساعة ٧؟", "كم الساعة بتوقيت مكة", "كم الساعة وكم البطارية؟",
            "كم الساعة؟ كم التاريخ؟", "كم الساعة وافتح واتساب", "كم ساعة", "كم ساعة باقي", "الساعة", "الساعة 7", "كم باقي على الصلاة", "كم باقي على الصلاة؟",
            "كم باقي", "كم باقي على رمضان", "متى المنبه", "كم الساعة المنبه", "صحني الساعة 7", "حط منبه الساعة 7", "كم سعر الساعة",
            "وش بكرة؟", "كم التاريخ بكرة", "كم التاريخ أمس", "وش يوم العيد", "وش اليوم الوطني", "وش عندي اليوم؟", "كم التاريخ الهجري بكرة", "كم رمضان هجري",
            "كم بطارية السماعة", "كم بطارية الساعة؟", "كم البطارية تكفي", "البطارية", "كم سعر البطارية", "الجوال يشحن", "الجوال ما يشحن؟", "ليش الجوال ما يشحن؟",
            "هل الجوال يشحن بسرعة؟", "كم صوت المنبه", "كم صوت الجرس؟", "الصوت", "ليش الصوت واطي", "كم الصوت المناسب؟",
            "what time is it in London?", "what time is it tomorrow", "what time is my alarm", "what time is it 7", "what time is sunset", "time", "what time",
            "what's the time and the date?", "what time is it? open WhatsApp", "what day is tomorrow", "what's the date tomorrow", "what day is Eid",
            "what date is Easter", "what's the Hijri date tomorrow", "how much battery does YouTube use", "what's my watch battery", "battery",
            "why isn't my phone charging?", "is my phone charging fast?", "is my watch charging", "what's the alarm volume", "what's the volume of a sphere",
            "don't tell me the time", "لا تقول لي كم الساعة", "كم الساعة لا قصدي كم التاريخ", "what time is it no I meant what's the date",
        )) assertNull(text, question(text))
    }

    @Test fun aQuestionMarkStillStopsAnAction() {
        for (text in listOf("شغل الكشاف؟", "ارفع الصوت؟", "الغ كتم الصوت؟", "افتح الإعدادات؟", "حط مؤقت 5 دقايق؟", "mute the volume?")) {
            assertNull(text, QuickRequest.command(text, false))
            assertNull(text, question(text))
        }
    }

    @Test fun pausesAndTrailingCorrectionsWait() {
        for (text in listOf("كم الساعة…", "كم الساعة...", "كم الساعة؟…", "كم الساعة لا قصدي", "كم البطارية، لا، قصدي…", "what time is it...",
            "what time is it? No, I meant")) {
            val request = SpeechDraft.Prepared(text)
            assertNull(text, request.question)
            assertTrue(text, request.pausedQuestion)
            assertFalse("$text must not stop running work", request.unfinished)
        }
        val draft = SpeechDraft { 0L }
        draft.partial("كم الساعة")
        assertNull("only the final words count", requireNotNull(draft.finish("كم الساعة في لندن")).request.question)
    }

    // ---- the words ----

    @Test fun arabicTimesFollowTheDay() {
        for ((clock, words) in mapOf(
            (0 to 0) to "الساعة 12 منتصف الليل.", (0 to 1) to "الساعة 12 ودقيقة بعد منتصف الليل.", (0 to 30) to "الساعة 12 ونص بعد منتصف الليل.",
            (1 to 0) to "الساعة وحدة بعد منتصف الليل.", (3 to 15) to "الساعة 3 وربع الفجر.", (5 to 0) to "الساعة 5 صباحًا.",
            (11 to 59) to "الساعة 11 و59 دقيقة صباحًا.", (12 to 0) to "الساعة 12 الظهر.", (12 to 2) to "الساعة 12 ودقيقتين الظهر.",
            (13 to 0) to "الساعة وحدة الظهر.", (14 to 20) to "الساعة ثنتين و20 دقيقة الظهر.", (15 to 5) to "الساعة 3 و5 دقايق العصر.",
            (17 to 45) to "الساعة 5 و45 دقيقة مساءً.", (23 to 59) to "الساعة 11 و59 دقيقة مساءً.",
        )) assertEquals(words, ar(PhoneQuestion.TIME, Facts(at(clock.first, clock.second))))
    }

    @Test fun englishTimes() {
        for ((clock, words) in mapOf((0 to 0) to "12 midnight", (0 to 5) to "12:05 AM", (9 to 0) to "9 AM", (11 to 59) to "11:59 AM",
            (12 to 0) to "12 noon", (12 to 1) to "12:01 PM", (13 to 30) to "1:30 PM", (23 to 59) to "11:59 PM"))
            assertEquals("It's $words.", en(PhoneQuestion.TIME, Facts(at(clock.first, clock.second))))
    }

    @Test fun datesNameTheDayAndTheMonth() {
        assertEquals("اليوم الثلاثاء 29 ديسمبر.", ar(PhoneQuestion.DATE))
        assertEquals("Today is Tuesday, December 29.", en(PhoneQuestion.DATE))
        val names = listOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")
        for ((i, name) in names.withIndex()) assertTrue(name, ar(PhoneQuestion.DATE, Facts(at(9, month = i + 1, day = 1)))!!.endsWith(" 1 $name."))
        assertEquals("Today is Sunday, March 1.", en(PhoneQuestion.DATE, Facts(at(0, month = 3, day = 1))))
    }

    @Test fun hijriDatesNameTheirCalendar() {
        // Published Umm al-Qura dates: 1 Ramadan 1445 and 1 Muharram 1446.
        val ramadan = Facts(at(9, year = 2024, month = 3, day = 11))
        assertEquals("اليوم الاثنين 1 رمضان 1445، حسب تقويم أم القرى.", ar(PhoneQuestion.HIJRI, ramadan))
        assertEquals("Today is Monday, 1 Ramadan 1445, by the Umm al-Qura calendar.", en(PhoneQuestion.HIJRI, ramadan))
        assertEquals("اليوم الأحد 1 محرم 1446، حسب تقويم أم القرى.", ar(PhoneQuestion.HIJRI, Facts(at(9, year = 2024, month = 7, day = 7))))
        assertNull("outside the tables", ar(PhoneQuestion.HIJRI, Facts(at(9, year = 2300))))
    }

    @Test fun batteryAndVolumeSayOnlyWhatAndroidReports() {
        fun facts(power: PhoneFacts.Power?) = Facts(battery = PhoneFacts.Battery(80, power))
        assertEquals("البطارية 80%.", ar(PhoneQuestion.BATTERY, facts(PhoneFacts.Power.NONE)))
        assertEquals("البطارية 80%، والجوال يشحن.", ar(PhoneQuestion.BATTERY, facts(PhoneFacts.Power.CHARGING)))
        assertEquals("إيه، يشحن. البطارية 80%.", ar(PhoneQuestion.CHARGING, facts(PhoneFacts.Power.CHARGING)))
        assertEquals("لا، ما يشحن. البطارية 80%.", ar(PhoneQuestion.CHARGING, facts(PhoneFacts.Power.NONE)))
        assertEquals("It's plugged in but not charging now. The battery is at 80%.", en(PhoneQuestion.CHARGING, facts(PhoneFacts.Power.PLUGGED)))
        assertEquals("The battery is at 80%.", en(PhoneQuestion.BATTERY, facts(null)))
        assertNull("unknown is not a no", en(PhoneQuestion.CHARGING, facts(null)))
        assertNull(en(PhoneQuestion.BATTERY, Facts(battery = null)))
        assertEquals("صوت الوسائط 40%.", ar(PhoneQuestion.VOLUME))
        assertEquals("The media volume is muted.", en(PhoneQuestion.VOLUME, Facts(volume = 0)))
        // level, scale, status, plugged. Status: 1 unknown, 2 charging, 3 discharging, 5 full.
        assertEquals(50, InstantAnswer.battery(100, 200, 2, 1)!!.percent)
        assertEquals(PhoneFacts.Power.CHARGING, InstantAnswer.battery(50, 100, 2, 1)!!.power)
        assertEquals(PhoneFacts.Power.PLUGGED, InstantAnswer.battery(100, 100, 5, 1)!!.power)
        assertEquals(PhoneFacts.Power.NONE, InstantAnswer.battery(50, 100, 3, 0)!!.power)
        assertNull(InstantAnswer.battery(50, 100, 1, -1)!!.power)
        assertNull(InstantAnswer.battery(-1, 100, 3, 0))
        assertNull(InstantAnswer.battery(50, 0, 3, 0))
    }

    // ---- the real chat loop ----

    private inner class Rig(override val readOnly: Boolean = false, override val guide: Boolean = false, override val quiet: Boolean = false,
        override val silent: Boolean = false, val known: Boolean = true) : ChatHands, ChatModel, ChatSettings {
        override val english = false
        override val drawing = false
        val time = VirtualTime()
        val requests = mutableListOf<String>()
        val said = mutableListOf<String>()
        val memory = mutableListOf<Line>()
        val ran = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory { memory += it }, this, { said += it }, {},
            PendingEnd(), { time.now }) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun ask(text: String) { chat.ask(text); time.run() }

        override fun answer(question: PhoneQuestion, english: Boolean) = if (known) InstantAnswer.say(question, Facts(), english) else null
        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        override suspend fun run(call: ToolCall): JSONObject = error("no tool expected")
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
            actionBatch(listOf(attempt.line), screen = null) { gate?.await(); beforeDispatch(); ran += attempt.line; DeviceActions.TORCH_ON }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() }
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "from the model"))), "fake")
        }
    }

    private val threeOClock = "الساعة 3 و5 دقايق العصر."

    @Test fun answersNeedNoModelAndAFollowUpSeesThem() {
        for (rig in listOf(Rig(), Rig(guide = true))) {
            rig.ask("كم الساعة؟")
            assertEquals(listOf(threeOClock), rig.said)
            assertEquals(threeOClock, Call.state.value.lines.last().text)
            assertEquals(listOf("كم الساعة؟", threeOClock), rig.memory.map { it.text })
            assertEquals(0, rig.requests.size)
            rig.ask("وفي لندن؟")
            val sent = rig.requests.single()
            assertTrue(sent.indexOf("كم الساعة؟") in 0 until sent.indexOf(threeOClock))
        }
    }

    @Test fun anAnswerNeitherWaitsForNorStopsARunningAction() {
        val rig = Rig()
        val gate = CompletableDeferred<Unit>().also { rig.gate = it }
        rig.ask("شغل الكشاف")
        assertTrue(rig.chat.busy)
        rig.ask("كم الساعة؟")
        assertEquals("answered while the action still runs", listOf(threeOClock), rig.said)
        assertTrue(rig.chat.busy)
        gate.complete(Unit)
        rig.time.run()
        assertEquals("the action was not taken for corrected", listOf("torch on"), rig.ran)
        assertEquals(listOf(threeOClock, "الكشاف شغال."), rig.said)
        assertEquals(0, rig.requests.size)
    }

    @Test fun privateSessionsAndUnknownFactsUseTheModel() {
        for (rig in listOf(Rig(readOnly = true), Rig(known = false))) {
            rig.ask("كم الساعة؟")
            assertEquals(1, rig.requests.size)
            assertEquals(listOf("from the model"), rig.said)
        }
    }

    @Test fun pausesAskAndPartialWordsSendNothing() {
        val rig = Rig()
        rig.chat.prepare(Any(), "كم الساعة")
        rig.time.run()
        assertEquals(emptyList<String>(), rig.said)
        rig.ask("كم الساعة…")
        assertEquals(listOf("وش تبغاني أسوي؟"), rig.said)
        assertEquals(0, rig.requests.size)
    }

    @Test fun quietShowsAndSilentStaysSilent() {
        val quiet = Rig(quiet = true)
        quiet.ask("كم الصوت؟")
        assertEquals(emptyList<String>(), quiet.said)
        assertEquals("صوت الوسائط 40%.", Call.state.value.lines.last().text)
        val silent = Rig(silent = true)
        silent.ask("كم الصوت؟")
        assertEquals(emptyList<String>(), silent.said)
        assertTrue(Call.state.value.lines.last().fromUser)
    }
}
