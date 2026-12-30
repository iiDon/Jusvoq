package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. When a chat step gets a picture, more reasoning, or no further model request. */
class StepRulesTest {
    private fun screen(vararg rows: String, app: String = "com.example.app") = "app: $app\n" + rows.joinToString("") { "$it\n" }
    private val full = screen("#1 button \"Wi-Fi\" (1 2)", "#2 text \"الشبكة\" (1 2)", "#3 switch \"Dark theme\" off (1 2)")

    @Test fun aScreenThatNamesItsControlsNeedsNoPicture() {
        assertFalse(PictureRule.poor(full))
        for ((why, poor) in mapOf(
            "hidden" to "app: \n(Private or hidden screen. Ask the user to switch apps or unlock. Do not guess coordinates.)",
            "empty" to "app: x\n(no readable elements: use the picture and X Y)\n",
            "error" to "phone control is off",
            "few" to screen("#1 button \"OK\" (1 2)", "#2 list \"\" (1 2)", "#3 button \"\" (1 2)", "#4 button \" \" (1 2)"),
            "gaps" to full + PictureRule.GAPS + "\n",
        )) assertTrue(why, PictureRule.poor(poor))
        // App text sits inside a row, so it cannot pretend to be the app's own line.
        assertFalse(PictureRule.poor(full + "#4 text \"${PictureRule.GAPS}\" (1 2)\n"))
    }

    private fun part(label: String, x: Int, pressable: Boolean = true, w: Int = 10) = PictureRule.Part(label, pressable, x, 0, x + w, 10)

    @Test fun controlsWithoutWordsAreGapsUnlessTheyOnlyFrameNamedOnes() {
        val named = (1..12).map { part("Item $it", it * 10) }
        assertFalse(PictureRule.gaps(named, drawn = false))
        assertTrue(PictureRule.gaps(named, drawn = true))
        assertFalse("One of many", PictureRule.gaps(named + part("", 500), false))
        assertTrue("Three of many", PictureRule.gaps(named + (0..2).map { part("", 500 + it * 10) }, false))
        assertTrue("One of two", PictureRule.gaps(listOf(part("Back", 0), part("", 500)), false))
        assertFalse("A frame", PictureRule.gaps(named + (0..2).map { part("", 0, w = 300) }, false))
        assertFalse("A list or a field", PictureRule.gaps(named + (0..4).map { part("", 500, pressable = false) }, false))
    }

    @Test fun largeDrawnContentIsAGap() {
        for (kind in listOf("android.webkit.WebView", "android.view.SurfaceView", "android.view.TextureView", "com.google.android.gms.maps.MapView"))
            assertTrue(kind, PictureRule.drawn(kind, "named", leaf = false, share = 0.5f))
        assertTrue("A photo", PictureRule.drawn("android.widget.ImageView", "", leaf = true, share = 0.4f))
        assertFalse("A described photo", PictureRule.drawn("android.widget.ImageView", "Sea", leaf = true, share = 0.4f))
        assertFalse("An avatar", PictureRule.drawn("android.widget.ImageView", "", leaf = true, share = 0.02f))
        assertFalse("A small web advert", PictureRule.drawn("android.webkit.WebView", "", leaf = false, share = 0.1f))
        assertFalse("A layout", PictureRule.drawn("android.widget.FrameLayout", "", leaf = false, share = 1f))
    }

    @Test fun questionsAboutLooksGetAPicture() {
        for (words in listOf("what do you see", "What's on my screen?", "what color is the car", "tap the gear icon", "what is this", "what does it look like",
            "draw a circle around it", "وش في الصورة", "وش تشوف؟", "ايش هذا", "وش لون السيارة", "اضغط على الأيقونة الزرقاء", "ارسم سهم", "وش في الشاشة",
            "وش مكتوب بالصورة", "وصف لي شكله")) assertTrue(words, PictureRule.asks(words))
        for (words in listOf("open wifi settings", "look for pizza", "call Sara", "افتح الإعدادات", "شوف لي آخر رسالة", "دور على مطعم", "حول خمسين ريال لأحمد",
            "turn on dark theme", "شغل المظهر الداكن")) assertFalse(words, PictureRule.asks(words))
    }

    @Test fun onlySeveralPartsOrAComparisonStartHarder() {
        for ((words, parts) in mapOf("open WhatsApp" to 1, "open WhatsApp." to 1, "open the app and tap orders" to 2, "open it, and then search, then share it" to 3,
            "افتح واتساب" to 1, "افتح واتساب وارسل لسارة" to 2, "افتح التطبيق وابحث عن بيتزا ثم اطلبها" to 3, "وين الواي فاي" to 1,
            "send Sara \"hi, and then call me. ok, bye\"" to 1, "ارسل لسارة «ثم نروح، وبعدها ناكل، ثم نرجع»" to 1)) assertEquals(words, parts, Difficulty.parts(words))
        for (words in listOf("find the cheapest flight", "which one is better", "قارن بين السعرين", "وش أرخص مطعم", "افتح التطبيق وابحث عن بيتزا ثم اطلبها"))
            assertTrue(words, Difficulty.hard(words))
        for (words in listOf("open WhatsApp and text Sara", "افتح واتساب وارسل لسارة", "turn the volume up", "خل الصوت أعلى")) assertFalse(words, Difficulty.hard(words))
    }

    private fun result(ok: Boolean, error: String = "") = JSONObject().put("ok", ok).put("error", error)

    @Test fun theUsersOwnNoIsNotAFailure() {
        assertFalse(StepResult.missed(result(true)))
        assertTrue(StepResult.missed(result(false, "click #4: element #4 is gone: look at the new screen")))
        assertTrue(StepResult.missed(result(true).put("found", false)))
        for (no in listOf("click #3: the user refused or did not answer: Press \"Pay\". Do not retry; ask them what they want", "the user cancelled sending",
            "Contact lookup declined. Do not retry.", PhoneControl.LOCKED)) assertFalse(no, StepResult.missed(result(false, no)))
    }

    private fun closing(line: String, receipt: String, after: String, before: String = full, ok: Boolean = true) = StepResult.closing(line,
        JSONObject().put("ok", ok).put("done", JSONArray().put(receipt)).put("screen", after), before, true, "[silent]")

    @Test fun onlyAConfirmedResultEndsTheTurn() {
        val settings = screen("#5 text \"A\" (1 2)", "#6 text \"B\" (1 2)", "#7 text \"C\" (1 2)", app = "com.android.settings")
        assertEquals("[silent]", closing("open \"Maps\"", "opened Maps", full))
        assertEquals("[silent]", closing("settings display", "Requested settings display; verify the resulting screen", settings))
        assertEquals("Flashlight on.", closing("torch on", DeviceActions.TORCH_ON, full))
        assertEquals("Volume 40%.", closing("volume 40", "media volume is 40%", full))
        assertEquals("Results are open in YouTube.", closing("search \"YouTube\" \"lofi\"", AppLinks.results("YouTube"), full))
        assertEquals("Directions are open in Maps. Start when you're ready.", closing("route \"Jeddah\"", AppLinks.directions("Maps"), full))
        assertEquals("Dark theme is on.", closing("click #3", "pressed", full.replace(" off", " on")))
        for ((why, reply) in mapOf(
            "failed" to closing("open \"Maps\"", "opened Maps", full, ok = false),
            "not readable yet" to closing("open \"Maps\"", "opened Maps", "app: x\n"),
            "a permission question" to closing("open \"Maps\"", "opened Maps", full.replace("com.example.app", "com.android.permissioncontroller")),
            "another app instead of Settings" to closing("settings display", "Requested", full, before = settings),
            "the same page as before" to closing("settings display", "Requested", settings, before = settings),
            "the switch did not move" to closing("click #3", "pressed", full),
            "another switch has the number" to closing("click #3", "pressed", full.replace("Dark theme\" off", "Other\" on")),
            "a button" to closing("click #1", "pressed", full),
            "a send" to closing("type #1 \"hi\" enter", "typed", full),
            "results that are not there yet" to closing("search \"Maps\" \"pizza\"", AppLinks.unseen("Maps", AppLinks.RESULTS), full),
            "a route that is not there yet" to closing("route \"Jeddah\"", AppLinks.unseen("Maps", AppLinks.DIRECTIONS), full),
            "a media key" to closing("media play", "sent play", full),
        )) assertNull(why, reply)
    }

    /** Spoken Arabic joins "and" to "then". Missing it ended a request after its first half. */
    @Test fun aJoinedThenIsASecondPart() {
        for (words in listOf("ابي الساعة وبعدين حط منبه", "افتح يوتيوب وبعدها شغل القرآن", "افتح الاعدادات وبعد كذا ارجع", "افتح الساعة وثم ارجع", "افتح الساعة بعدين ارجع"))
            assertEquals(words, 2, Difficulty.parts(words))
        for (words in listOf("كم ثمن الجوال", "open android settings", "افتح صفحة الثمن"))
            assertEquals("a word that only begins like it: $words", 1, Difficulty.parts(words))
    }
}
