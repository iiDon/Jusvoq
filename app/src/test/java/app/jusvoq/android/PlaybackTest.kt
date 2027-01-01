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

/** "Play … on YouTube": how many model requests it takes, and what proves that something plays. */
class PlaybackTest {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
    }

    private val title = "سورة الكهف كاملة"
    private fun page(app: String, vararg rows: String) = "app: $app\n" + rows.mapIndexed { i, row -> "#${i + 11} button \"$row\" (500 ${60 + i * 90})\n" }.joinToString("")
    private val home = page("com.example.launcher", "Gallery", "Clock", "Mail")
    private val list = page(AppLinks.YOUTUBE, "Sponsored", title, "$title مكررة", "Shorts")
    private val video = page(AppLinks.YOUTUBE, title, "Like", "Share", "Subscribe")
    private val withAd = page(AppLinks.YOUTUBE, title, "Sponsored · 1 of 2 · 0:14", "Skip ad", "Like")

    private inner class Rig(private val sensed: Boolean = true, private val english: Boolean = true, guide: Boolean = false) : ChatHands, ChatModel {
        val time = VirtualTime()
        val requests = ArrayList<String>()
        val said = ArrayList<String>()
        val ran = ArrayList<String>()
        val script = ArrayDeque<Any>()
        var screen = home
        var results = list
        var after = video
        /** From when to when the media stream is active, after the press. */
        var sound: LongRange? = 800L..Long.MAX_VALUE
        var before = false
        var voice = false
        var level = true
        var pressedAt: Long? = null
        var searchReceipt = AppLinks.results("YouTube")
        var pressReceipt = "pressed \"$title\""
        var fails = false
        var pressFails: String? = null
        var onRun: () -> Unit = {}
        override val appNames = AppNames(listOf("YouTube" to AppLinks.YOUTUBE, "Spotify" to AppLinks.SPOTIFY))
        override val player = if (!sensed) null else object : Player {
            override val active get() = before || pressedAt?.let { at -> sound?.let { time.now - at in it } } == true
            override val ownVoice get() = voice
            override val audible get() = level
            override fun media(app: String) = AppLinks.media(app)
        }
        val chat = Chat(CoroutineScope(SupervisorJob() + time), this, this, ChatMemory {}, object : ChatSettings {
            override val guide = guide
            override val english = this@Rig.english
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, { said += it }, {}, PendingEnd(), { time.now }) {}

        fun ask(text: String, vararg steps: Any) = apply { script.addAll(steps); chat.ask(text); time.run() }

        override val readOnly = false
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen() = screen
        override suspend fun picture(): String? = null
        private fun execute(c: Command): String {
            when (c.verb) {
                "search" -> { screen = results; if (AppLinks.player(searchReceipt) != null) pressedAt = time.now; return searchReceipt }
                "click" -> { pressFails?.let { throw ActionFailed(it) }; screen = after; pressedAt = time.now; return pressReceipt }
                "open" -> { screen = page(AppLinks.YOUTUBE, "Home", "Search", "You"); return "opened YouTube" }
            }
            return "media volume is 20%"
        }
        override suspend fun run(call: ToolCall): JSONObject {
            val lines = call.args.getJSONArray("lines")
            return actionBatch((0 until lines.length()).map(lines::getString), { onRun(); screen }) { ran += it.verb; execute(it) }
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit) =
            actionBatch(listOf(attempt.line), screen = null) { beforeDispatch(); ran += it.verb; execute(it) }
        override suspend fun write(answer: String) {}
        override fun stop() {}
        override suspend fun transcribe(wav: String) = ""
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            requests += turns.joinToString("\n") { it.content.toString() + it.observation }
            if (fails) error("offline")
            delay(500)
            val part = when (val next = script.removeFirstOrNull()) {
                is JSONObject -> JSONObject().put("functionCall", JSONObject().put("name", "act").put("id", "c${requests.size}").put("args", next))
                else -> JSONObject().put("text", next ?: "Done.")
            }
            return Turn(JSONObject().put("role", "model").put("parts", JSONArray().put(part)), "fake")
        }
    }

    private fun act(vararg lines: String) = JSONObject().put("lines", JSONArray(lines.toList()))
    private fun last(vararg lines: String) = act(*lines).put("finishes", true)
    private val press = last("click #12")
    private val search = act("search \"YouTube\" \"سورة الكهف\"")
    private val known = listOf("شغل سورة الكهف في اليوتيوب", "play سورة الكهف on YouTube")

    @Test fun playingSomethingNeedsNoRequestToConfirmThatItPlays() {
        fun row(name: String, requests: Int, words: String, sensed: Boolean, vararg steps: Any, set: Rig.() -> Unit = {}): Rig {
            val rig = Rig(sensed).apply(set).ask(words, *steps)
            println("PLAY %s, sound %s: %d requests, says %s".format(name, if (sensed) "sensed" else "unknown", rig.requests.size, rig.said))
            assertEquals(name, requests, rig.requests.size)
            return rig
        }
        for (words in known) {
            val rig = row("a sentence the phone knows", 1, words, true, press)
            assertEquals(listOf("search", "click"), rig.ran)
            assertEquals(listOf("Playing \"$title\"."), rig.said)
            row("a sentence the phone knows", 2, words, false, press)
        }
        val free = "could you put on سورة الكهف from YouTube for the kids"
        row("in other words", 2, free, true, search, press)
        row("in other words", 3, free, false, search, press)
        val three = "open YouTube, search for سورة الكهف, play the first"
        row("three steps", 2, three, true, search, press)
        row("three steps", 3, three, false, search, press)
        val spotify: Rig.() -> Unit = { searchReceipt = AppLinks.asked("Spotify") }
        assertEquals(listOf("Playing in Spotify."), row("Spotify", 0, "play سورة الكهف on Spotify", true, set = spotify).said)
        assertEquals(listOf("I asked Spotify to play it. I can't confirm that it started."), row("Spotify", 0, "play سورة الكهف on Spotify", false, set = spotify).said)
    }

    @Test fun theModelGetsTheOpenResultsAndIsToldToChooseAtOnce() {
        val rig = Rig().ask(known[0], press)
        val sent = rig.requests.single()
        assertTrue(known[0] in sent && "Click the best match below now with finishes=true" in sent && "results opened" in sent && "#12" in sent)
        // A search that only looks things up still ends with its results.
        val look = Rig().ask("ابحث في يوتيوب عن سورة الكهف")
        assertEquals(0, look.requests.size)
        assertEquals(listOf("Results are open in YouTube."), look.said)
        assertEquals(listOf("شغّلت «$title»."), Rig(english = false).ask(known[0], press).said)
        // The model can still ask or say that nothing fits.
        assertEquals(listOf("None of these fits."), Rig().ask(known[0], "None of these fits.").said)
    }

    // ---- the phone chooses by itself, see [VideoRows] ----

    private val real = page(AppLinks.YOUTUBE, "إعلان - تعلم القرآن - سيتم فتح الرابط في نافذة جديدة", "$title - 31 دقيقة و35 ثانية -  - تلاوات - 1.2 مليون مشاهدة - قبل 4 أشهر - تشغيل الفيديو",
        "سورة الكهف - 28 دقيقة -  - أحمد - 3 آلاف مشاهدة - قبل سنة - تشغيل الفيديو")

    @Test fun aResultWithoutDoubtNeedsNoModel() {
        for (words in known) {
            val rig = Rig().apply { results = real }.ask(words)
            println("PLAY the phone chooses: %d requests, says %s".format(rig.requests.size, rig.said))
            assertEquals(0, rig.requests.size)
            assertEquals(listOf("search", "click"), rig.ran)
            assertEquals(listOf("Playing \"$title\"."), rig.said)
        }
        val taste = Rig().apply { results = real }.ask("شغل اجمل تلاوة سورة الكهف في اليوتيوب", press)
        assertEquals("A taste is for the model", 1, taste.requests.size)
        assertTrue("Nothing was pressed" in taste.requests[0])
    }

    @Test fun whatThePhoneChoseIsNotPressedAgain() {
        for ((why, set) in listOf<Pair<String, Rig.() -> Unit>>("An ad first" to { after = withAd }, "No sound" to { sound = null }, "Music before" to { before = true },
            "Another app" to { after = page("com.android.chrome", "A", "B", "C") })) {
            val rig = Rig().apply { results = real; set() }.ask(known[0], "Here it is.")
            assertEquals(why, listOf("search", "click"), rig.ran)
            assertEquals(why, 1, rig.requests.size)
            assertTrue(why, "no proof that it plays" in rig.requests[0] && "Look at the screen below" in rig.requests[0] && "Nothing was pressed" !in rig.requests[0])
            assertTrue("$why: the page as it is now", rig.after.lines()[1] in rig.requests[0])
        }
        assertTrue("shows an ad" in Rig().apply { results = real; after = withAd }.ask(known[0]).requests[0])
        val alone = Rig().apply { results = real; sound = null; fails = true }.ask(known[0])
        assertEquals(listOf("I pressed the video, but I can't confirm that it plays."), alone.said)
    }

    @Test fun aPressThatFailsOrACorrectionLeavesItToTheUserAndTheModel() {
        val failed = Rig().apply { results = real; pressFails = "The button changed. Inspect it again." }.ask(known[0], "I see.")
        assertEquals(1, failed.requests.size)
        assertTrue("which did not work" in failed.requests[0] && "The button changed" in failed.requests[0])
        val rig = Rig().apply { results = real; sound = null }
        rig.onRun = { rig.onRun = {}; rig.time.later(400) { rig.chat.ask("no, the short one") } }
        rig.ask(known[0])
        assertEquals(1, rig.requests.size)
        assertTrue("no, the short one" in rig.requests[0] && "chose a result without a model" in rig.requests[0])
        val stopped = Rig().apply { results = real; sound = null }
        stopped.onRun = { stopped.time.later(400) { stopped.chat.ask("stop") } }
        assertEquals(0, stopped.ask(known[0]).requests.size)
    }

    @Test fun withoutAModelTheResultsAreStillTheAnswer() {
        val rig = Rig().apply { fails = true }.ask(known[0])
        assertEquals(listOf("Results are open in YouTube."), rig.said)
        val late = Rig().apply { onRun = { fails = true }; sound = null }.ask(known[0], press)
        assertEquals("Not after something was pressed", listOf("Request failed. Check the provider settings."), late.said)
    }

    @Test fun resultsThatAreStillLoadingGetAMoment() {
        val empty = page(AppLinks.YOUTUBE, "سورة الكهف")
        val rig = Rig().apply { results = empty; time.later(600) { screen = list } }.ask(known[0], press)
        assertTrue(title in rig.requests.single())
        val never = Rig().apply { results = empty }.ask(known[0], "Nothing came.")
        assertEquals(1, never.requests.size)
    }

    @Test fun anythingButANewSoundGoesBackToTheModel() {
        fun more(why: String, set: Rig.() -> Unit): Rig = Rig().apply(set).ask(known[0], press).also {
            assertEquals(why, 2, it.requests.size)
            assertEquals(why, listOf("Done."), it.said)
        }
        more("Something played before") { before = true }
        more("Our own voice") { voice = true }
        more("The volume is off") { level = false }
        more("A page that plays nothing") { sound = null }
        more("A sound that ends at once") { sound = 300L..600L }
        more("Too late to know") { sound = 9_000L..Long.MAX_VALUE }
        more("Another app came up") { after = page("com.android.chrome", "A", "B", "C") }
        more("A press that changed nothing") { pressReceipt = "pressed \"$title\"" + PressReceipt.UNCHANGED }
        val ad = more("An ad first") { after = withAd }
        assertTrue("the page shows an ad" in ad.requests.last() && "Skip ad" in ad.requests.last())
        // The page that is open after the wait is the one the model sees.
        val later = more("The ad came later") { time.later(1_500) { screen = withAd }; sound = 2_000L..Long.MAX_VALUE }
        assertTrue("Skip ad" in later.requests.last())
        assertEquals("Not marked", 2, Rig().ask(known[0], act("click #12")).requests.size)
        assertEquals("Not a media app", 2, Rig().apply { results = page("com.android.chrome", title, "$title 2", "C"); after = results }.ask(known[0], press).requests.size)
    }

    @Test fun aPartThatIsMissingOrAQuestionStillNeedsTheModel() {
        assertEquals(3, Rig().ask("open YouTube, search for سورة الكهف, play the first and send it to Sara", search, press).requests.size)
        assertEquals(3, Rig().ask("make the volume 20, find سورة الكهف on YouTube, play the first", search, press).requests.size)
        assertEquals(3, Rig().ask("which one is good? put on سورة الكهف from YouTube", search, press).requests.size)
        val both = Rig().ask(known[0], last("volume 20", "click #12"))
        assertEquals(1, both.requests.size)
        assertEquals(listOf("Volume 20%. Playing \"$title\"."), both.said)
    }

    @Test fun aCorrectionEndsTheWait() {
        val rig = Rig().apply { sound = null }
        rig.onRun = { rig.onRun = {}; rig.time.later(400) { rig.chat.ask("no, the short one") } }
        rig.ask(known[0], press)
        assertEquals(2, rig.requests.size)
        assertTrue("no, the short one" in rig.requests.last())
        assertTrue("Well before the limit", rig.time.now < 3_000)
    }

    @Test fun onlyTheTitleIsSaid() {
        fun title(name: String) = PlayProof.title("pressed \"$name\"")
        assertEquals("Surah Al-Kahf", title("Surah Al-Kahf - 28 minutes, 3 seconds - Go to chan"))
        assertEquals("سورة الكهف", title("سورة الكهف - 28 دقيقة و3 ثوان - الانتقال إلى القناة"))
        assertEquals("Top 10 - 2026", title("Top 10 - 2026"))
        assertEquals("A long title is cut at a word…", title("A long title is cut at a word".padEnd(60, 'x').let { "A long title is cut at a word" + " " + "x".repeat(30) }))
        assertEquals("A button says nothing about the sound", "", title("Play all"))
        assertEquals("", title("تشغيل"))
        assertNull(PlayProof.title("pressed"))
        assertNull(PlayProof.title("typed"))
        assertEquals("Playing.", PlayProof.said("", true))
    }

    /** What YouTube 2027-01 really says, English and Arabic. */
    @Test fun theRealWordsOfYouTube() {
        fun title(name: String) = PlayProof.title("pressed \"$name\"")
        assertEquals("lofi hip hop radio 📚 beats to study", title("lofi hip hop radio 📚 beats to study -  -  - Lofi Girl"))
        assertEquals("Creamy Chili Spaghetti Recipe", title("Creamy Chili Spaghetti Recipe, 12 thousand views, NovaVision"))
        assertEquals("كبسة دجاج سهلة وسريعة", title("كبسة دجاج سهلة وسريعة, 360 ألف مشاهدة, مطبخ"))
        assertEquals("درب السلام: موسيقى هادئة للنوم", title("درب السلام: موسيقى هادئة للنوم - 3 ساعات، و4 دقائق"))
        assertEquals("موسيقى هادئة للاسترخاء", title("موسيقى هادئة للاسترخاء - ساعة، و58 دقيقة، و20"))
        assertEquals("Best of lofi hip hop 2021 ✨ [beats to relax/study to]", title("Best of lofi hip hop 2021 ✨ [beats to relax/study to] - 6 hou"))

        for (label in listOf("Sponsored My Ad Center", "Sponsored · 2 of 2 My Ad Center", "Skip ad · Skip", "Skip · Skip ad", "TikTok - Videos, Shop & LIVE · Sponsored · 1 of 2",
            "Visit advertiser", "LIKE AD", "إعلان · 1 من أصل 2 مركز إدارة الإعلانات", "تخطّي الإعلان · التخطّي", "زيارة صفحة المعلن", "أعجبني الإعلان"))
            for (also in listOf("Share", "Sponsored - Temu - 11 seconds - Link opens in new window", "إعلان - تيك توك - تنزيل"))
                assertTrue("$label, $also", PlayProof.ad(page(AppLinks.YOUTUBE, title, also, label), list))
        for ((card, label) in listOf("Sponsored - 15 seconds - HONOR - Link opens in new window" to "Sponsored · HONOR", "إعلان - تيك توك - تنزيل" to "إعلان · تيك توك"))
            assertFalse(label, PlayProof.ad(page(AppLinks.YOUTUBE, title, card, label), page(AppLinks.YOUTUBE, title)))
        val cut = page(AppLinks.YOUTUBE, "سورة الكهف - \"القارئ", "Visit advertiser")
        assertTrue("a cut label with one quotation mark hides nothing", PlayProof.ad(cut, list))
    }

    @Test fun resultsOfASlowConnectionAreWaitedFor() {
        val rig = Rig().apply { results = page(AppLinks.YOUTUBE, title, "Home"); time.later(2_500) { screen = list } }.ask(known[0], press)
        assertEquals(1, rig.requests.size)
    }

    @Test fun anAdIsKnownByItsOwnLabelsOnly() {
        for (label in listOf("Skip ad", "Skip ads", "Sponsored", "Sponsored · 1 of 2 · 0:14", "Ad · 0:15", "Ad 1 of 2", "Advertisement", "Visit advertiser",
            "Video will play after ad", "تخطي الإعلان", "تخطي الإعلانات", "إعلان", "إعلان · 0:15", "ممول"))
            assertTrue(label, PlayProof.ad(page(AppLinks.YOUTUBE, label), list.replace("Sponsored", "x")))
        for (label in listOf("How ads work", "Adele - Hello", "إعلانات رمضان القديمة", "Sponsored by nobody", "Add to playlist"))
            assertFalse(label, PlayProof.ad(page(AppLinks.YOUTUBE, label), ""))
        assertFalse("It was in the list already", PlayProof.ad(list, list))
    }

    @Test fun onlyAWholeRequestToPlayIsOne() {
        val apps = AppNames(listOf("YouTube" to AppLinks.YOUTUBE, "Spotify" to AppLinks.SPOTIFY))
        fun plays(words: String) = SpeechDraft.Prepared(words, apps).plays
        for (words in listOf("شغل سورة الكهف في اليوتيوب", "شغلي لي أنشودة من سبوتيفاي", "Play Adele on YouTube", "please play Adele on Spotify")) assertTrue(words, plays(words))
        for (words in listOf("ابحث عن سورة الكهف في اليوتيوب", "search YouTube for play dough", "شغل اليوتيوب", "شغل الفيديو في يوتيوب", "play")) assertFalse(words, plays(words))
    }
}
