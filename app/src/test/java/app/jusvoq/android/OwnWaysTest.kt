package app.jusvoq.android

import app.jusvoq.android.OwnStep.Kind
import app.jusvoq.android.WayScreen.Part
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Issue #75. Ways the phone learns from its user: the real [Chat], [OwnWays], [WayTrail] and [WayReplay] on a synthetic phone. */
class OwnWaysTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Disk(var text: String? = null) : WayStore {
        var writes = 0
        override fun read() = text
        override fun write(text: String?) { this.text = text; writes++ }
    }

    private class Page(val title: String, val parts: List<Part>, val to: Map<String, String> = emptyMap(), val more: List<Part> = emptyList(), val app: String = NOTES)

    /** Titles that must never reach a model, a trace or a log. The screen the model reads here does not hold them. */
    private fun pages() = mutableMapOf(
        "home" to Page("Secret home", listOf(Part(1, "Secret settings"), Part(2, "Other")), mapOf("Secret settings" to "settings")),
        "settings" to Page("Secret options", listOf(Part(3, "Look")), mapOf("Secret display" to "display"),
            more = listOf(Part(4, "Secret display"), Part(5, "Secret night", on = false), Part(6, "Secret night"))),
        "display" to Page("Secret display page", listOf(Part(7, "Secret deep")), mapOf("Secret deep" to "home")),
    )

    private inner class Rig(override val readOnly: Boolean = false, guide: Boolean = false, val english: Boolean = true, val disk: Disk = Disk()) : ChatHands, ChatModel {
        val time = VirtualTime()
        val pages = pages()
        var at = ""
        var scrolled = false
        var version = 1L
        var build = "17"
        var language = "en"
        var enabled = true
        var locked = false
        var dialog = false
        var front: String? = null
        var ignores = false
        /** Fails the press of this title, before or after it was sent. */
        var fails: Pair<String, ActionFailed>? = null
        var texts = ""
        var confirms = false
        var opens = 0
        val pressed = mutableListOf<String>()
        val requests = mutableListOf<String>()
        val traces = mutableListOf<String>()
        val said = mutableListOf<String>()
        val timings = RequestTimes()
        val script = ArrayDeque<Any>()
        var onLook: () -> Unit = {}
        var onModel: () -> Unit = {}
        val book = WayBook(disk) { time.now }
        var hinted = 0
        fun hints() = Call.state.value.lines.count { it.text == WaysHint.SAID.en || it.text == WaysHint.SAID.ar }

        private val page get() = pages[at]
        fun shown(): WayScreen = page?.let { p ->
            val parts = p.parts + if (scrolled) p.more else emptyList()
            WayScreen(front ?: p.app, if (dialog) parts.map { it.copy(front = false) } + Part(90, "OK") else parts, texts = texts, page = p.title)
        } ?: WayScreen("launcher", emptyList(), page = "Home")

        private fun open() { at = "home"; scrolled = false; opens++ }
        private fun press(title: String, on: Boolean?) {
            pressed += title
            if (ignores) return
            val p = page!!
            fun flip(all: List<Part>) = all.map { if (it.title == title && it.on != null) it.copy(on = on == false) else it }
            if (on != null) pages[at] = Page(p.title, flip(p.parts), p.to, flip(p.more), p.app)
            else p.to[title]?.let { at = it; scrolled = false }
        }

        override val ways = if (readOnly) null else OwnWays(book, { enabled && !guide && !locked }, { WayPlace(version, build, language) }, ::shown,
            hint = WaysHint({ !enabled && hinted == 0 && !guide }) { hinted++ }) { before, run ->
            before()
            run(object : ReplayPhone {
                override fun now() = time.now
                override suspend fun sleep(ms: Long) = delay(ms)
                override suspend fun ready() {
                    currentCoroutineContext()[ChatInputGuard]?.awaitCurrent()
                    if (locked) throw ActionFailed(PhoneControl.LOCKED)
                }
                override suspend fun open(line: String) { delay(300); assertEquals("open \"$NOTES\"", line); open() }
                override suspend fun look(): WayScreen { delay(20); onLook(); return shown() }
                override suspend fun press(part: Part) {
                    delay(50)
                    val failure = fails?.takeIf { it.first == part.title }?.second
                    if (failure !is NotSent) press(part.title, part.on)
                    failure?.let { throw it }
                }
                override suspend fun reveal(title: String) { if (page!!.more.none { it.title == title }) throw ActionFailed("no exact match"); scrolled = true }
            })
        }

        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = guide
            override val english get() = this@Rig.english
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, { traces += it }, PendingEnd(), { time.now }, times = timings) {}

        init {
            Call.access = SessionAccess(preview = readOnly)
            Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        }

        fun start(text: String) = chat.ask(checkNotNull(SpeechDraft { time.now }.finish(text)).also { it.firstDispatch { _, _ -> } })
        fun ask(text: String) { start(text); time.run() }

        /** The model does [lines] one by one and then says [reply]. */
        fun teach(text: String, lines: List<String> = TASK, reply: String = "Done.") {
            script.clear()
            script.addAll(lines)
            script += JSONObject().put("text", reply)
            ask(text)
        }
        fun known(text: String = ASK) = book.find(WayWords.key(text)) != null

        override fun readOnlyGuard(): ReadOnlyTurn? = if (readOnly) ReadOnlyTurn(Call.access, { Call.access }) { "window" } else null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = "the screen"
        override suspend fun picture(): String? = null
        override fun window(): Any? = "window"
        /** Records like [Agent.execute] does. */
        override suspend fun run(call: ToolCall): JSONObject {
            if (call.name != "act") return JSONObject().put("ok", true).put("found", true)
            return actionBatch(listOf(call.args.getJSONArray("lines").getString(0)), { "the screen" }) { c ->
                val trail = currentCoroutineContext()[WayTrail]
                val name = (c.target as? Target.Named)?.text ?: (c.target as? Target.Ref)?.let { t -> shown().parts.find { it.id == t.id }?.title }
                trail?.before(c, name, ::shown)
                if (confirms) trail?.spoil(WayTrail.Why.USER_WAS_ASKED)
                when (c.verb) {
                    "open" -> open()
                    "scroll" -> scrolled = true
                    "click" -> (c.target as? Target.Ref).let { t -> shown().parts.first { if (t != null) it.id == t.id else Titles.key(it.title) == Titles.key(name!!) } }.let { press(it.title, it.on) }
                }
                trail?.after(::shown)
                "ok"
            }
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject = error("no shortcut expected")
        override suspend fun write(answer: String) {}
        override fun answer(question: PhoneQuestion, english: Boolean) = "It is five."
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            onModel()
            requests += system + tools + turns.joinToString("\n") { it.content.toString() + it.observation }
            val part = when (val next = script.removeFirstOrNull()) {
                is JSONObject -> next
                is String -> JSONObject().put("functionCall", JSONObject().put("name", next.substringBefore('|', "act")).put("id", "c${requests.size}")
                    .put("args", JSONObject().put("lines", JSONArray(listOf(next.substringAfter('|'))))))
                else -> JSONObject().put("text", "from the model")
            }
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    /** A phone that did [TASK] twice for [text] and is asked again. */
    private fun taught(text: String = ASK, lines: List<String> = TASK, english: Boolean = true, disk: Disk = Disk()) = Rig(english = english, disk = disk).apply {
        repeat(2) { teach(text, lines); undo() }
        assertTrue(text, known(text))
        fresh()
    }

    private fun Rig.undo() { pages.putAll(pages()); at = ""; scrolled = false }
    private fun Rig.fresh() { pressed.clear(); requests.clear(); said.clear(); script.clear(); opens = 0 }

    // ---- learning ----

    @Test fun theSameStepsTwiceAreLearnedAndThenNeedNoModel() {
        for ((text, english) in listOf(ASK to true, "ابغى المظهر الليلي في تطبيق الملاحظات" to false)) {
            val rig = Rig(english = english)
            rig.teach(text)
            assertFalse("once is not enough", rig.known(text))
            rig.undo()
            rig.teach(text, TASK.take(2))
            assertTrue("the second time still asks the model", rig.requests.size > TASK.size + 1)
            rig.undo()
            rig.teach(text)
            assertFalse("other steps in between start again", rig.known(text))
            rig.undo()
            rig.teach(text)
            assertTrue(rig.known(text))
            rig.undo()
            rig.fresh()
            rig.ask(text)
            assertEquals(0, rig.requests.size)
            assertEquals(1, rig.opens)
            assertEquals(listOf("Secret settings", "Secret night"), rig.pressed)
            assertEquals(listOf(if (english) "Secret night is on." else "Secret night: شغال."), rig.said)
            val times = rig.timings.list.value.first()
            assertEquals(AnswerRoute.PHONE, times.route)
            assertEquals(0, times.modelSteps)
            assertNotNull(times.actionDone)
        }
    }

    @Test fun aNumberAndANameAndASearchGiveTheSameSteps() {
        val rig = Rig()
        rig.teach(ASK, listOf("open \"Notes\"", "click #1", "scroll down", "click #4", "click #7"))
        assertFalse("a plain scroll takes a step of the three", rig.known())
        assertEquals(0, rig.book.list.value.size)
        rig.teach("open my display page", listOf("open \"Notes\"", "click #1", "scroll down", "click #4"))
        rig.undo()
        rig.teach("open my display page", listOf("open \"Notes\"", "find|x", "click @\"secret settings\"", "scroll to @\"Secret display\"", "click @\"Secret display\""))
        val way = rig.book.find("open my display page")!!
        assertEquals(listOf(Kind.OPEN, Kind.CLICK, Kind.SCROLL, Kind.CLICK), way.steps.map { it.kind })
        assertEquals(listOf(NOTES, "Secret settings", "Secret display", "Secret display"), way.steps.map { it.title })
        rig.undo()
        rig.fresh()
        rig.ask("Open my display page.")
        assertEquals(listOf("Secret settings", "Secret display"), rig.pressed)
        assertEquals("the open page is the answer", emptyList<String>(), rig.said)
        assertEquals(0, rig.requests.size)
    }

    /** Android 17 often shows no readable window right after a page was requested. */
    @Test fun aPageThatIsUnreadableForAMomentIsStillLearned() {
        val row = Part(1, "Sound")
        val blank = WayScreen("", emptyList())
        val home = WayScreen("settings.app", listOf(row), page = "Settings")
        val sound = WayScreen("settings.app", listOf(Part(2, "Volume")), page = "Sound")
        for ((line, kind, title) in listOf(Triple("settings home", Kind.SETTINGS, "home"), Triple("open \"Settings\"", Kind.OPEN, "settings.app"))) {
            val trail = WayTrail("show the sound page")
            trail.before(Lines.parse(line), null) { home }
            trail.after { blank }
            trail.before(Lines.parse("click #1"), "Sound") { home }
            trail.after { blank }
            val (from, to) = listOf("Settings", "Sound").map { WayProof("settings.app", WayProof.mark(it)) }
            assertEquals(listOf(OwnStep(kind, title, null, from), OwnStep(Kind.CLICK, "Sound", from, to, by = OwnStep.By.PAGE)), trail.finish(sound))
        }
        val other = WayTrail("show the sound page")
        other.before(Lines.parse("settings home"), null) { home }
        other.after { home }
        other.before(Lines.parse("click #1"), "Sound") { WayScreen("other.app", listOf(row), page = "Settings") }
        assertNull("Another app in between", other.finish(sound))
    }

    @Test fun openingAnAppAloneIsAWayToo() {
        val rig = taught("take me to my notes", listOf("open \"Notes\""))
        rig.ask("take me to my notes")
        assertEquals(1, rig.opens)
        assertEquals(0, rig.requests.size)
    }

    @Test fun nothingElseIsEverLearned() {
        fun never(why: String, text: String = ASK, lines: List<String> = TASK, reply: String = "Done.", set: Rig.() -> Unit = {}) {
            val rig = Rig()
            repeat(3) { rig.undo(); rig.set(); rig.teach(text, lines, reply) }
            assertFalse(why, rig.known(text))
            assertEquals(why, emptyList<OwnWay>(), rig.book.list.value)
            assertNull(why, rig.disk.text)
        }
        for (line in listOf("type \"hi\"", "type #1 \"hi\" enter", "press enter", "press back", "link \"https://x.y\"", "search \"YouTube\" \"cats\"", "route \"Riyadh\"",
            "drag #1 #2", "click 500 500", "do #1 \"Archive\"", "hold #1", "set #1 40", "media play", "volume 30", "torch on", "timer 60", "switch wifi off", "circle #1", "scroll left #1"))
            never(line, lines = listOf("open \"Notes\"", line))
        never("nothing was opened first", lines = listOf("click #1"), set = { at = "home" })
        never("two apps", lines = listOf("open \"Notes\"", "open \"Notes\""))
        never("four more steps", lines = listOf("open \"Notes\"", "click #1", "scroll to @\"Secret display\"", "click #4", "click #7"))
        never("an unknown tool", lines = listOf("open \"Notes\"", "remember|x"))
        never("a failed step", lines = listOf("open \"Notes\"", "nonsense"))
        never("a confirmation", set = { confirms = true })
        never("a list that was only scrolled", lines = listOf("open \"Notes\"", "scroll down"))
        never("a switch that did not move", set = { ignores = true })
        never("a click without a new page", lines = listOf("open \"Notes\"", "click #2"))
        never("a second control with that name", set = { pages["home"] = pages["home"]!!.let { Page(it.title, it.parts + Part(9, "Secret settings"), it.to) } })
        for ((title, names) in listOf("Delete note" to listOf("Delete note"), "Send" to listOf("Send"), "Row" to listOf("Row · Pay 20 SAR"), "Call Ali" to listOf("Call Ali"),
            "اتصال" to listOf("اتصال"), "Play" to listOf("Play"), "تشغيل" to listOf("تشغيل"), "gear" to listOf("", "gear")))
            never("$title $names", lines = listOf("open \"Notes\"", "click #1"), set = { pages["home"] = Page("Secret home", listOf(Part(1, title, names = names)), mapOf(title to "settings")) })
        never("another app on the way", lines = listOf("open \"Notes\"", "click #1"), set = { pages["settings"] = Page("x", emptyList(), app = "com.other") })
        never("the dialer", lines = listOf("open \"Phone\"", "click #1"), set = { pages.replaceAll { _, p -> Page(p.title, p.parts, p.to, p.more, "com.google.android.dialer") } })
        for (reply in listOf("I couldn't find it.", "ما قدرت ألقاه.", "Which one do you mean?", "You have 12 notes.", "x".repeat(130))) never(reply, reply = reply)
        never("turned off", set = { enabled = false })
        never("locked", set = { locked = true })
    }

    @Test fun onlyWholeRequestsThatMeanTheSameEveryTimeCount() {
        for (text in listOf("turn on night mode in notes", "open my display page", "ابغى الوضع الليلي في الملاحظات", "وريني صفحة العرض", "افتح لي إعدادات الواتساب", "please show the storage page"))
            assertTrue(text, WayWords.learnable(text))
        for (text in listOf("notes", "what is on my screen", "how do I open notes", "open notes?", "كيف افتح الملاحظات", "وش آخر رسالة", "كم باقي من المساحة", "can you open notes",
            "open notes and turn on night mode", "افتح الملاحظات وشغل الوضع الليلي", "افتح الملاحظات والإعدادات", "open notes, then settings", "افتح الملاحظات بعدين الإعدادات",
            "افتح هذا الملف", "اضغط على الثاني", "افتح الصفحة زي قبل", "شغله في الملاحظات", "open this page", "open notes again", "open the second note", "open the last note", "make text bigger",
            "افتح الملاحظات مرة ثانية", "no, I meant notes", "لا قصدي الملاحظات", "don't open notes", "open notes if it rains", "send my notes", "ارسل ملاحظاتي", "اتصل على محمد", "call my office",
            "tell me my notes", "read my notes", "open notes…", "stop the task", "x".repeat(100) + " " + "y".repeat(40)))
            assertFalse(text, WayWords.learnable(text))
    }

    @Test fun whatIsPlayedIsNotLearnedInArabicEither() {
        for (text in listOf("شغل لي فيديو هادي", "شغل سورة الكهف في اليوتيوب", "ممكن تشغل لي موسيقى هادية", "شغلي الأغاني العربية", "سمعني سورة الملك", "play a calm video"))
            assertFalse(text, WayWords.learnable(text))
        for (text in listOf("شغل الوضع الليلي في تطبيق الخرائط", "شغل الخط العريض", "افتح اعدادات الفيديو")) assertTrue(text, WayWords.learnable(text))
    }

    @Test fun aCorrectedOrInterruptedRunTeachesNothing() {
        for (interrupt in listOf<Rig.() -> Unit>({ start("in the dark one") }, { chat.stop() })) {
            val rig = Rig()
            repeat(3) {
                rig.undo()
                var steps = 0
                rig.onModel = { if (++steps == 3) rig.interrupt() }
                rig.teach(ASK)
                assertTrue(steps >= 3)
            }
            assertEquals(emptyList<OwnWay>(), rig.book.list.value)
        }
    }

    // ---- repeating ----

    @Test fun onlyTheSameWholeSentenceCounts() {
        val rig = taught()
        for (text in listOf("Turn on night mode in notes.", "please turn on night mode in notes")) assertNotNull(text, rig.ways!!.find(text))
        for (text in listOf("turn on night mode in notes now", "turn on night mode", "turn off night mode in notes")) assertNull(text, rig.ways!!.find(text))
    }

    @Test fun nothingIsSentEarlyForAKnownSentence() {
        val rig = taught()
        assertEquals(SentenceEnd.COMPLETE, rig.chat.silenceAfter(ASK))
        rig.chat.prepare(Any(), ASK)
        rig.time.run()
        assertEquals(0, rig.requests.size)
        assertEquals("partial words never act", 0, rig.opens)
        rig.chat.prepare(Any(), "turn on night mode in photos")
        rig.time.run()
        assertEquals("others are still prepared", 1, rig.requests.size)
    }

    @Test fun guidePrivateAndLockedSessionsAskTheModel() {
        val disk = Disk()
        taught(disk = disk)
        for (rig in listOf(Rig(guide = true, disk = disk), Rig(readOnly = true, disk = disk), Rig(disk = disk).apply { locked = true }, Rig(disk = disk).apply { enabled = false })) {
            rig.ask(ASK)
            assertEquals(1, rig.requests.size)
            assertEquals(0, rig.opens)
        }
    }

    // ---- the hint while the setting is off ----

    private fun off(english: Boolean = true) = Rig(english = english).apply { enabled = false }
    private fun Rig.twice(text: String = ASK, lines: List<String> = TASK, reply: String = "Done.") = repeat(2) { teach(text, lines, reply); undo() }

    @Test fun theSameRequestTwiceBringsTheHintOnceAndKeepsNothingElse() {
        for (english in listOf(true, false)) {
            val rig = off(english)
            rig.teach(ASK); rig.undo()
            assertEquals(0, rig.hints())
            rig.teach("  " + ASK.uppercase()); rig.undo()
            assertEquals(1, rig.hints())
            assertEquals(1, rig.hinted)
            assertEquals("Shown, never read", listOf("Done.", "Done."), rig.said)
            assertEquals("The reply is still above it", "Done.", Call.state.value.lines.let { it[it.size - 2].text })
            rig.twice()
            rig.twice("open the notes display")
            assertEquals(1, rig.hints())
            assertEquals(0, rig.disk.writes)
            assertFalse(rig.known())
        }
    }

    @Test fun theHintNeedsTwoFinishedRunsThatCouldBeLearned() {
        fun none(why: String, rig: Rig = off(), run: Rig.() -> Unit) { rig.run(); assertEquals(why, 0, rig.hints() + rig.hinted) }
        none("Different requests") { teach(ASK); undo(); teach("open the notes display"); undo() }
        none("Not finished") { twice(reply = "I couldn't find it.") }
        none("Another meaning each time") { twice("open that secret display again") }
        none("Only an answer") { twice(lines = emptyList()) }
        none("A step that is never learned") { twice(lines = TASK + "press back") }
        none("Too many steps") { twice(lines = TASK + List(4) { "click \"Other\"" }) }
        none("The user had to agree") { confirms = true; twice() }
        none("The setting is on", Rig()) { twice() }
        none("Guide mode", Rig(guide = true).apply { enabled = false }) { twice() }
        none("Private", Rig(readOnly = true).apply { enabled = false }) { twice() }
        none("Shown in an earlier session") { hinted = 1; twice(); hinted = 0 }
    }

    @Test fun aNewRequestComesBeforeTheHint() {
        val rig = off()
        rig.teach(ASK); rig.undo()
        rig.script.addAll(TASK); rig.script += JSONObject().put("text", "Done.")
        rig.onModel = { if (rig.script.size == 1) rig.time.later(1_000) { rig.start("what is that") } }
        rig.ask(ASK)
        rig.onModel = {}; rig.undo()
        assertEquals(0, rig.hints())
        rig.teach(ASK)
        assertEquals("The next repeat brings it", 1, rig.hints())
    }

    @Test fun theFirstDifferenceIsLeftToTheModelWithATrueNote() {
        fun differs(why: String, presses: Int, set: Rig.() -> Unit) {
            val rig = taught()
            rig.set()
            rig.ask(ASK)
            assertEquals("$why: one request, from the open page", 1, rig.requests.size)
            val sent = rig.requests.single()
            assertTrue("$why: $sent", why in sent && "from the app, not the user" in sent && ASK in sent)
            assertEquals(why, presses, rig.pressed.size)
            assertEquals("$why: nothing is pressed twice", rig.pressed.distinct(), rig.pressed)
            assertTrue(sent, (if (presses == 0) "pressed nothing" else "pressed $presses control") in sent)
            assertEquals("the reply is the model's", listOf("from the model"), rig.said)
            assertTrue("one miss is not enough to forget", rig.known())
            assertEquals(1, rig.book.list.value.single().missed)
            assertEquals(AnswerRoute.NORMAL, rig.timings.list.value.first().route)
        }
        fun Rig.page(name: String, change: (Page) -> Page) { pages[name] = change(pages.getValue(name)) }
        differs("not on this page", 0) { page("home") { Page(it.title, listOf(Part(2, "Other")), it.to) } }
        differs("not on this page", 0) { page("home") { Page(it.title, listOf(Part(1, "Secret settings 2")), it.to) } }
        differs("Several controls", 0) { page("home") { Page(it.title, it.parts + Part(9, "Secret settings"), it.to) } }
        differs("Another page", 0) { page("home") { Page("Welcome", it.parts, it.to) } }
        differs("Another app", 0) { front = "com.other" }
        differs("Another window", 0) { dialog = true }
        differs("needs the user's confirmation", 0) { page("home") { Page(it.title, listOf(Part(1, "Secret settings", names = listOf("Secret settings · Delete all"))), it.to) } }
        differs("cannot be used", 0) { page("home") { Page(it.title, listOf(Part(1, "Secret settings", enabled = false)), it.to) } }
        differs("not in the list", 1) { page("settings") { Page(it.title, it.parts, it.to) } }
        differs("after the press", 1) { ignores = true }
        differs("after the press", 1) { page("settings") { Page("Sign in", it.parts, it.to, it.more) } }
        differs("no proof that it worked", 1) { ignores = true }
    }

    @Test fun aPressThatWasNeverSentDoesNotCountAsPressed() {
        for ((title, before) in listOf("Secret settings" to 0, "Secret night" to 1)) {
            val rig = taught().apply { fails = title to NotSent("The button changed. Inspect it again.") }
            rig.ask(ASK)
            val sent = rig.requests.single()
            assertEquals(before, rig.pressed.size)
            assertTrue(sent, (if (before == 0) "pressed nothing" else "pressed 1 control once") in sent && "it was not pressed" in sent && "you may press it" in sent)
            assertFalse(sent, "no proof that it worked" in sent || "do not repeat" in sent)
            val doubt = taught().apply { fails = title to ActionFailed("The button changed. Inspect it again.") }
            doubt.ask(ASK)
            assertEquals(before + 1, doubt.pressed.size)
            assertTrue("The press was interrupted" in doubt.requests.single() && "do not repeat it" in doubt.requests.single())
        }
    }

    @Test fun aSwitchThatFallsBackIsNoSuccess() {
        val rig = taught()
        var fell = false
        rig.onLook = { if (rig.pressed.size == 2 && !fell) { fell = true; rig.time.later(150) { rig.pages["settings"] = pages().getValue("settings") } } }
        rig.ask(ASK)
        assertEquals("pressed once and left to the model", listOf("Secret settings", "Secret night"), rig.pressed)
        assertTrue("no proof that it worked" in rig.requests.single())
        assertEquals(listOf("from the model"), rig.said)
    }

    @Test fun aSwitchThatIsAlreadyRightIsNotPressed() {
        val rig = taught()
        rig.pages["settings"] = Page("Secret options", listOf(Part(5, "Secret night", on = true)))
        rig.ask(ASK)
        assertEquals(listOf("Secret settings"), rig.pressed)
        assertEquals(listOf("Secret night is on."), rig.said)
    }

    @Test fun anotherVersionBuildOrLanguageAsksTheModelAndLearnsAgain() {
        for (change in listOf<Rig.() -> Unit>({ version = 2 }, { build = "18" }, { language = "ar" })) {
            val rig = taught()
            rig.change()
            rig.teach(ASK)
            assertTrue(rig.requests.size > 1)
            assertFalse("the old way is gone", rig.known())
            rig.undo()
            rig.teach(ASK)
            rig.undo()
            rig.fresh()
            rig.ask(ASK)
            assertEquals(0, rig.requests.size)
        }
    }

    @Test fun aCorrectionALockAndATouchStopItAndAreNoMiss() {
        fun Rig.whenPressed(block: () -> Unit) { var once = false; onLook = { if (pressed.size == 1 && !once) { once = true; block() } } }
        val corrected = taught()
        corrected.whenPressed { corrected.start("in the photos app instead") }
        corrected.ask(ASK)
        assertEquals("no further press", 1, corrected.pressed.size)
        assertEquals("only the new words are asked", 1, corrected.requests.size)
        val locked = taught()
        locked.whenPressed { locked.locked = true }
        locked.ask(ASK)
        assertEquals(1, locked.pressed.size)
        assertEquals(listOf("Unlock the phone first."), locked.said)
        assertEquals(0, locked.requests.size)
        // CallService stops the chat when the user touches the screen.
        val touched = taught()
        touched.whenPressed { touched.chat.stop() }
        touched.ask(ASK)
        assertEquals(1, touched.pressed.size)
        assertEquals(0, touched.requests.size)
        for (rig in listOf(corrected, locked, touched)) assertEquals(0, rig.book.list.value.single().missed)
    }

    // ---- forgetting ----

    @Test fun twoMissesInARowForgetIt() {
        val rig = taught()
        fun miss() { rig.front = "com.other"; rig.ask(ASK); rig.front = null; rig.undo() }
        miss()
        rig.ask(ASK)
        assertEquals("a run that worked starts the count again", 0, rig.book.list.value.single().missed)
        rig.undo()
        miss()
        assertTrue(rig.known())
        miss()
        assertFalse(rig.known())
        assertNull("an empty list leaves no file", rig.disk.text)
    }

    @Test fun rejectingItRightAfterwardsForgetsItAndUndoesNothing() {
        for (text in listOf("لا مو كذا", "غلط", "لا، غلط", "not that", "wrong", "No, that's wrong!", "مو هذا اللي ابغاه")) {
            val rig = taught()
            rig.ask(ASK)
            val pressed = rig.pressed.toList()
            rig.ask(text)
            assertFalse(text, rig.known())
            assertEquals("$text: only the model decides what comes next", pressed, rig.pressed)
            assertEquals(1, rig.requests.size)
        }
        // The phone answered something itself in between, which did nothing.
        val asked = taught()
        asked.ask(ASK)
        asked.ask("what time is it")
        assertEquals("It is five.", asked.said.last())
        asked.ask("wrong")
        assertFalse(asked.known())
        for (text in listOf("open my photos page", "wrongful termination law page", "notes about that")) {
            val rig = taught()
            rig.ask(ASK)
            rig.ask(text)
            assertTrue(text, rig.known())
            rig.ask("wrong")
            assertTrue("something else was said in between", rig.known())
        }
    }

    // ---- keeping it ----

    @Test fun nothingLearnedReachesTheModelATraceOrTheSpeedPage() {
        val rig = taught()
        rig.ask(ASK)
        rig.ask("open my photos page")
        rig.undo()
        rig.front = "com.other"
        rig.ask(ASK)
        assertEquals(2, rig.requests.size)
        val speed = RequestTimesText.all(rig.timings.list.value, true) + rig.timings.list.value
        for (text in rig.requests + speed) for (word in listOf("Secret settings", "Secret display", "Secret home", "Secret options", NOTES)) assertFalse("$word in $text", word in text)
        assertTrue("later requests know that something was done", "the phone repeated this task" in rig.requests[0])
        for (word in listOf("Secret settings", "Secret display page", "Secret home", NOTES)) assertFalse(word, rig.traces.any { word in it && !it.startsWith("act ") })
    }

    @Test fun whatIsKeptSurvivesAndHasALimitAndCanBeDeleted() {
        val disk = Disk()
        val first = taught(disk = disk)
        val again = WayBook(disk)
        assertEquals(first.book.find(WayWords.key(ASK)), again.find(WayWords.key(ASK)))
        assertEquals(4, again.list.value.single().steps.size)
        var clock = 0L
        val book = WayBook(Disk()) { clock++ }
        fun way(i: Int) = OwnWay("task $i", "Task $i", WayPlace(1, "b", "en"), listOf(OwnStep(Kind.OPEN, "a", null, WayProof("a", "A"))))
        for (i in 1..WayBook.MOST) repeat(2) { book.add(way(i)) }
        book.worked("task 1")
        book.add(way(99))
        assertEquals(WayBook.MOST, book.list.value.size)
        assertNotNull("used lately", book.find("task 1"))
        assertNull("the oldest unused one is out", book.find("task 2"))
        book.remove("task 3")
        assertNull(book.find("task 3"))
        book.clear()
        assertEquals(emptyList<OwnWay>(), book.list.value)
        again.clear()
        assertNull(disk.text)
        assertNull("broken data is no way", WayBook(Disk("not json")).find("task 1"))
    }

    private companion object {
        const val NOTES = "com.example.notes"
        const val ASK = "turn on night mode in notes"
        val TASK = listOf("open \"Notes\"", "click #1", "scroll to @\"Secret night\"", "click #5")
    }
}
