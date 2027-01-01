package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** A synthetic accessibility node. */
internal class FakeNode(override val area: Area, private val kids: List<FakeNode>) : UiNode {
    override var parent: UiNode? = null
    init { kids.forEach { it.parent = this } }
    override val count get() = kids.size
    override fun child(i: Int): UiNode = kids[i]
    override var kind = "android.view.View"
    override var visible = true
    override var clickable = false
    override var longClickable = false
    override var checkable = false
    override var checked = false
    override var partly = false
    override var editable = false
    override var scrollable = false
    override var enabled = true
    override var selected = false
    override var focused = false
    override var password = false
    override var heading = false
    override var important = false
    override var text = ""
    override var desc = ""
    override var hint = ""
    override var showsHint = false
    override var state = ""
    override var tooltip = ""
    override var error = ""
    override var pane = ""
    override var viewId = ""
    override var expanded: Boolean? = null
    override var percent: Int? = null
    override var labeledBy: UiNode? = null
    override var labelFor: UiNode? = null
    override var actions = emptyList<NodeAction>()
    override var sideways = false
    override var collection = false
    override var total = 0
    override var position: Int? = null
}

/** Issues #75 and #6. What the model reads about a screen, on synthetic trees in English and Arabic. */
class ScreenTextTest {
    private val w = 1000
    private val h = 2000

    private fun node(l: Int, t: Int, r: Int, b: Int, vararg kids: FakeNode, set: FakeNode.() -> Unit = {}) = FakeNode(Area(l, t, r, b), kids.toList()).apply(set)
    private fun text(words: String, l: Int, t: Int, r: Int = l + 400, b: Int = t + 40, set: FakeNode.() -> Unit = {}) = node(l, t, r, b) { text = words; set() }
    private fun button(l: Int, t: Int, words: String = "", set: FakeNode.() -> Unit = {}) = node(l, t, l + 100, t + 100) { clickable = true; desc = words; set() }
    private fun toggle(l: Int, t: Int, on: Boolean = false, set: FakeNode.() -> Unit = {}) = node(l, t, l + 100, t + 60) { clickable = true; checkable = true; checked = on; set() }
    private fun list(vararg rows: FakeNode, set: FakeNode.() -> Unit = {}) = node(0, 100, w, h, *rows) { scrollable = true; collection = true; set() }

    private fun read(vararg roots: FakeNode) = ScreenText(w, h).apply { roots.forEach { add(it) } }
    private fun lines(page: ScreenText): List<String> { page.finish(); return page.rows.mapIndexedNotNull { i, r -> page.line(i + 1, r).takeIf { r.shown } } }
    /** Without the numbers and the positions, which are not the point here. */
    private fun plain(page: ScreenText) = lines(page).map { it.substringAfter(' ').substringBeforeLast(" (") }
    private fun plain(vararg roots: FakeNode) = plain(read(*roots))
    private fun names(row: Listed) = Element.names(row.label, row.name?.title.orEmpty(), row.name?.about.orEmpty(), row.control, "")

    @Test fun aLetterAboveTheFirstNameOfAGroupIsNotItsTitle() {
        fun person(at: Int, name: String, letter: String? = null) = node(0, 100 + at * 200, w, 300 + at * 200,
            *listOfNotNull(letter?.let { text(it, 20, 150 + at * 200, 80) }, text(name, 120, 150 + at * 200)).toTypedArray()) { clickable = true; position = at }
        fun titles(vararg rows: FakeNode) = read(node(0, 0, w, h, text("D", 0, 0), list(*rows))).let { page -> page.readings().let { all -> page.rows.mapNotNull { all[it]?.titles } } }
        assertEquals(listOf(listOf("Cara"), listOf("Clem"), listOf("Diana Dixon"), listOf("Dora"), listOf("Eve")),
            titles(person(0, "Cara", "C"), person(1, "Clem"), person(2, "Diana Dixon", "D"), person(3, "Dora"), person(4, "Eve", "E")))
        assertEquals(listOf(listOf("Cara"), listOf("D", "Diana Dixon"), listOf("Dora")), titles(person(0, "Cara"), person(1, "Diana Dixon", "D"), person(2, "Dora")))
        // A button in such a row gets no name rather than the letter.
        val row = node(0, 100, w, 300, text("D", 20, 150, 80), text("Diana Dixon", 120, 150), toggle(860, 150)) { clickable = true; position = 0 }
        assertTrue(read(list(row)).rows.none { it.name?.title == "D" })
    }

    @Test fun rowsKnowTheirPlaceInTheirList() {
        val page = read(node(0, 0, w, h, text("Contacts", 0, 0), list(*Array(3) { i ->
            node(0, 100 + i * 200, w, 300 + i * 200, text("Name $i", 100, 120 + i * 200)) { clickable = true; position = 40 + i } })))
        val rows = page.rows.filter { it.item != null }
        assertEquals(listOf("Name 0", "Name 1", "Name 2"), rows.map { it.label })
        assertEquals(listOf(40, 41, 42), rows.map { it.item!!.position })
        assertEquals(1, rows.map { it.item!!.list }.distinct().size)
        assertNull("the title is outside", page.rows.first { it.label == "Contacts" }.item)
        val spins = node(0, 700, w, 800, node(400, 720, 500, 780) { kind = "android.widget.ProgressBar" })
        assertTrue(ScreenText.loading(list(text("Name", 0, 120), spins)))
        assertFalse("a download with a value", ScreenText.loading(list(node(0, 700, w, 800) { kind = "android.widget.ProgressBar"; percent = 40 })))
    }

    /** Only what takes no press itself needs a tap at its place, and only that waits for the page. */
    @Test fun aPressGoesToTheElementWhereverItIs() {
        val label = text("Wi-Fi", 0, 0)
        val row = node(0, 0, w, 100, label) { clickable = true }
        assertSame(row, ScreenText.presses(row))
        assertSame("the words in a row", row, ScreenText.presses(label))
        assertNull("not for a long press", ScreenText.presses(label, long = true))
        assertNull("drawn by the app itself", ScreenText.presses(node(0, 0, 100, 100, text("Play", 0, 0)).child(0)))
        var deep = text("far inside", 0, 0)
        val inner = deep
        repeat(6) { deep = node(0, 0, w, 100, deep) }
        node(0, 0, w, 100, deep) { clickable = true }
        assertNull("a page around it is another target", ScreenText.presses(inner))
    }

    /** A Settings row with two targets: the text opens a page, the switch changes the setting. [rtl]: the switch is on the left. */
    private fun twoTargets(top: Int, title: String, summary: String, on: Boolean, rtl: Boolean = false, at: Int = 0): FakeNode {
        val x = if (rtl) 200 else 0
        return node(0, top, w, top + 150,
            node(x, top, x + 800, top + 150, text(title, x + 40, top + 20), text(summary, x + 40, top + 80)) { clickable = true },
            toggle(if (rtl) 40 else 860, top + 45, on)) { position = at }
    }

    /** A Settings row that is one target: the switch inside cannot be pressed itself. */
    private fun oneTarget(top: Int, title: String, summary: String, on: Boolean) = node(0, top, w, top + 150,
        text(title, 40, top + 20), text(summary, 40, top + 80), toggle(860, top + 45, on) { clickable = false }) { clickable = true }

    @Test fun aRowAndItsSwitchAreTwoNamedTargets() {
        for ((title, summary, rtl) in listOf(Triple("Wi-Fi", "Connected", false), Triple("الواي فاي", "متصل", true))) {
            val page = read(list(twoTargets(100, title, summary, true, rtl), twoTargets(250, "Bluetooth", "Off", false, rtl, 1)))
            assertEquals(listOf("list \"\"", "button \"$title · $summary\"", "switch \"$title\" on", "button \"Bluetooth · Off\"", "switch \"Bluetooth\" off"), plain(page))
            val called = page.rows.map { ScreenText.Called(it.label, if (it.control) it.name?.title.orEmpty() else "", it.name?.shared == true, it.node.clickable) }
            // The name alone opens the row. Its switch needs its number.
            assertEquals(1, ScreenText.meant(title, called))
        }
    }

    @Test fun aSwitchInARowThatCannotBePressedAnswersToItsName() {
        for ((title, summary) in listOf("Dark theme" to "Never on", "المظهر الداكن" to "ما يشتغل أبد")) {
            val row = node(0, 100, w, 250, text(title, 40, 120), text(summary, 40, 180), toggle(860, 145)) { position = 0 }
            val page = read(list(row))
            assertEquals("The title is not said twice", listOf("list \"\"", "text \"$summary\"", "switch \"$title\" off"), plain(page))
            val called = page.rows.map { ScreenText.Called(it.label, if (it.control) it.name?.title.orEmpty() else "", it.name?.shared == true, it.node.clickable) }
            assertEquals(page.rows.indexOfFirst { it.control }, ScreenText.meant(title, called))
        }
    }

    /** Android 17's list of app notifications: the switch repeats the name of the app. */
    @Test fun aSwitchThatSaysTheNameOfItsRowNeedsItsNumber() {
        for (summary in listOf("", " · 41 hours ago", " · قبل ساعة")) {
            val all = listOf(ScreenText.Called("Play Store$summary", "", false, true), ScreenText.Called("Play Store", "", false, true, control = true),
                ScreenText.Called("Quick Share", "", false, true, control = true))
            assertEquals(0, ScreenText.meant("Play Store", all))
            assertEquals("Without such a row the switch answers", 2, ScreenText.meant("Quick Share", all))
        }
    }

    @Test fun aSwitchThatOnlyShowsTheStateOfItsRowIsOneLineWithIt() {
        assertEquals(listOf("switch \"Dark theme · Never on\" on"), plain(oneTarget(100, "Dark theme", "Never on", true)))
        // A frame without words around the switch: the frame is the switch.
        val row = node(0, 100, w, 250, node(0, 100, 800, 250, text("NFC", 40, 120)) { clickable = true },
            node(850, 100, w, 250, toggle(860, 145) { clickable = false }) { clickable = true }) { position = 0 }
        assertEquals(listOf("button \"NFC\"", "switch \"NFC\" off"), plain(row))
    }

    @Test fun androidsOwnRelationsComeFirst() {
        val label = text("Airplane mode", 40, 900)
        assertEquals("switch \"Airplane mode\" off", plain(node(0, 0, w, h, label, toggle(860, 100) { labeledBy = label })).last())
        assertEquals("button \"\" of \"More options\"", plain(node(0, 0, w, h, button(860, 100) { tooltip = "More options" })).last())
        val target = toggle(860, 145)
        val row = node(0, 100, w, 250, text("Sound", 40, 110), text("Vibration", 40, 180) { labelFor = target }, target) { position = 0 }
        assertEquals("switch \"Vibration\" off", plain(row).last())
        val secret = text("1234", 40, 900) { password = true }
        assertEquals("switch \"\" off", plain(node(0, 0, w, h, toggle(860, 100) { labeledBy = secret })).last())
        assertEquals("switch \"\" off", plain(node(0, 0, w, h, toggle(860, 100) { labeledBy = text("Gone", 0, 0) { visible = false } })).last())
    }

    @Test fun noNameIsGuessed() {
        fun lastOf(vararg kids: FakeNode) = plain(list(node(0, 100, w, 300, *kids) { position = 0 })).filter { it.startsWith("switch") || it.startsWith("button \"\"") }
        assertEquals("Two switches, one title", listOf("switch \"\" off", "switch \"\" off"), lastOf(text("Alarm", 40, 120), toggle(700, 145), toggle(860, 145)))
        assertEquals("Two titles side by side", listOf("switch \"\" off"), lastOf(text("Calls", 40, 160, 300), text("Texts", 400, 160, 700), toggle(860, 145)))
        assertEquals("A caption above the row", listOf("switch \"\" off"), lastOf(text("Display", 40, 100), text("Dark theme", 40, 220), toggle(860, 210)))
        assertEquals("Two buttons", listOf("button \"\"", "button \"\""), lastOf(text("Song", 40, 160), button(700, 145), button(860, 145)))
        // Another row of the same page never lends its name, however near it is.
        assertEquals(listOf("switch \"\" off"), plain(node(0, 0, w, h, text("Wi-Fi", 40, 100), toggle(860, 100))).filter { it.startsWith("switch") })
        assertEquals(listOf("switch \"\" off"), plain(list(text("Wi-Fi", 40, 100), toggle(860, 100))).filter { it.startsWith("switch") })
        // A heading of the item and words such as "Off" are no second title.
        assertEquals(listOf("switch \"Dark theme\" off"), lastOf(text("Display", 40, 100) { heading = true }, text("Dark theme", 40, 160), text("Off", 700, 160, 760), toggle(860, 150)))
    }

    @Test fun aButtonWithoutWordsSaysWhereItIsAndTheIdIsOnlyAHint() {
        val row = node(0, 100, w, 250, text("Sea", 40, 120), text("Artist", 40, 180), button(860, 120) { viewId = "app:id/overflow" }) { clickable = true }
        assertEquals(listOf("button \"Sea · Artist\"", "button \"\" of \"Sea\""), plain(row))
        assertEquals("button \"\" id:voice_call_button", plain(button(1, 1) { viewId = "app:id/voice_call_button" }).single())
        for (id in listOf("app:id/button3", "app:id/0_resource_name_obfuscated", "app:id/icon", "app:id/a1b", "x\" on", "")) assertEquals(id, "", ScreenText.hint(id))
        assertEquals("delete button", ScreenText.hintWords("deleteButton"))
    }

    @Test fun aSliderHasOneTitleAndNeverSeveralRows() {
        fun slider(top: Int, value: Int) = node(40, top, 900, top + 60) { percent = value }
        assertEquals("slider \"السطوع\" 40%", plain(node(0, 100, w, 300, text("السطوع", 40, 110), text("40%", 900, 210, 990), slider(200, 40))).last())
        assertEquals(listOf("slider \"\" 10%", "slider \"\" 20%"),
            plain(node(0, 100, w, 500, text("Media", 40, 110), slider(160, 10), text("Ring", 40, 260), slider(310, 20))).filter { it.startsWith("slider") })
    }

    @Test fun stateIsSaidOnceAndShort() {
        fun one(set: FakeNode.() -> Unit) = plain(button(1, 1, "Tile", set)).single()
        assertEquals("switch \"Tile\" on is \"Home network\"", one { checkable = true; checked = true; state = "On, Home network" })
        assertEquals("switch \"Tile\" off", one { checkable = true; state = "غير مفعّل" })
        assertEquals("switch \"Tile\" partly on", one { checkable = true; partly = true })
        assertEquals("button \"Tile\" selected", one { selected = true; state = "Selected" })
        assertEquals("button \"Tile\" collapsed", one { expanded = false })
        assertEquals("button \"Tile\" disabled", one { enabled = false })
        assertEquals("button \"Tile\" is \"3 'new' on\"", one { state = "3 \"new\"\non" })
        assertEquals("slider \"Volume\" 40%", plain(node(0, 0, 500, 50) { desc = "Volume"; percent = 40; state = "٤٠ في المئة" }).single())
        assertEquals("heading \"Network\"", plain(text("Network", 0, 0) { heading = true }).single())
    }

    @Test fun aFieldTellsItsNameFromItsValue() {
        fun field(set: FakeNode.() -> Unit) = plain(node(0, 0, 500, 80) { editable = true; clickable = true; set() }).single()
        assertEquals("field \"Search\"", field { text = "Search"; hint = "Search"; showsHint = true })
        assertEquals("field \"البحث\" has \"بيتزا\" focused", field { text = "بيتزا"; hint = "البحث"; focused = true })
        assertEquals("field \"\" has \"hi\"", field { text = "hi" })
        assertEquals("field \"Email\" has \"a\" error \"Not valid\"", field { text = "a"; hint = "Email"; error = "Not valid" })
    }

    /** Nothing about a password may be said that was not said before: its hint and its focus. */
    @Test fun aPasswordStaysHidden() {
        val by = text("My secret label", 0, 200)
        val secret = node(0, 0, 500, 80) { editable = true; clickable = true; password = true; text = "hunter2"; hint = "PIN"; focused = true
            state = "hunter2"; error = "hunter2 is wrong"; tooltip = "hunter2"; viewId = "app:id/hunter2_field"; labeledBy = by; pane = "hunter2" }
        assertEquals("password-field \"PIN\" focused", plain(secret).single())
        val page = read(list(node(0, 300, w, 400, node(0, 300, 400, 340) { password = true; text = "hunter2" }, toggle(860, 310)) { position = 0 }, secret))
        assertEquals("", page.finish())
        assertFalse((lines(page).joinToString() + page.texts + page.rows.mapNotNull { it.name?.about }).contains("hunter2"))
    }

    @Test fun aListSaysHowFarItGoes() {
        fun rows(range: IntRange) = range.mapIndexed { i, at -> node(0, 100 + i * 100, w, 200 + i * 100, text("Item $at", 0, 110 + i * 100)) { clickable = true; position = at } }.toTypedArray()
        assertEquals("list \"\" 3-7 of 20", plain(list(*rows(2..6)) { total = 20 }).first())
        assertEquals("list \"\"", plain(list(*rows(0..4)) { total = 5 }).first())
        val down = NodeAction(android.R.id.accessibilityActionScrollDown, "")
        val up = NodeAction(android.R.id.accessibilityActionScrollUp, "")
        assertEquals("list \"\" more below", plain(list { actions = listOf(down) }).first())
        assertEquals("list \"\" more above and below", plain(list { actions = listOf(down, up) }).first())
    }

    @Test fun repeatedDecorativeAndCoveredThingsAreLeftOut() {
        val same = text("Title", 0, 0)
        assertEquals(listOf("text \"Title\""), plain(node(0, 0, 500, 80, same) { desc = "Title" }))
        assertEquals(listOf("text \"★\"", "text \"3\"", "text \"و\""), plain(node(0, 0, w, h, text("•", 0, 0), text("|", 0, 50), text(" — ", 0, 100), text("★", 0, 150), text("3", 0, 200), text("و", 0, 250))))
        // A box around a named button says nothing. Around a button without words it might.
        assertEquals(listOf("button \"Play\""), plain(node(0, 0, 120, 120, button(0, 0, "Play")) { clickable = true }))
        // The page under an open shade or dialog cannot be touched.
        val page = ScreenText(w, h).apply {
            add(node(0, 0, w, 900, button(0, 0, "Dialog")), Area(0, 0, w, 900))
            add(node(0, 0, w, h, button(0, 300, "Under"), button(0, 1200, "Beside"), node(0, 0, w, 800) { kind = "android.view.SurfaceView" }))
        }
        assertEquals(listOf("button \"Dialog\"", "button \"Beside\""), plain(page))
        assertFalse("A covered video needs no picture", page.gaps())
        // An empty window in front hides nothing.
        assertEquals(1, ScreenText(w, h).apply { add(node(0, 0, w, h), Area(0, 0, w, h)); add(button(0, 300, "Under")) }.rows.size)
    }

    @Test fun thePageTitleIsSaidWhenNoLineHasIt() {
        assertEquals("Network", read(node(0, 0, w, h, text("Wi-Fi", 0, 0)) { pane = "Network" }).finish())
        assertEquals("", read(node(0, 0, w, h, text("Network", 0, 0)) { pane = "Network" }).finish())
        // What a learned task compares: the page's own name, a heading near the top, the window.
        assertEquals("Network", read(node(0, 0, w, h, text("Network", 0, 0)) { pane = "Network" }).name("App"))
        assertEquals("الشبكة", read(node(0, 0, w, h, text("x", 0, 0), text("الشبكة", 0, 100) { heading = true })).name("App"))
        assertEquals("App", read(node(0, 0, w, h, text("Today", 0, 900) { heading = true })).name("App"))
    }

    /** A name from the row must not get past the question that the row itself would raise. */
    @Test fun aSwitchInASensitiveRowIsSensitive() {
        for ((title, summary) in listOf("Allow notifications" to "All apps", "Unknown apps" to "Allow from this source", "السماح بالإشعارات" to "كل التطبيقات")) {
            val row = read(list(twoTargets(100, title, summary, false))).rows.single { it.control }
            assertEquals(title, Rules.Ask.CONFIRM, Rules.ask(names(row), ""))
        }
        val safe = read(list(twoTargets(100, "Wi-Fi", "Connected", false))).rows.single { it.control }
        assertEquals(Rules.Ask.NOTHING, Rules.ask(names(safe), ""))
        // A button without words stays unknown, so the gate still looks at it. A telling hint makes it ask at once.
        assertEquals("", Element.names("", "Sea", "Sea · Artist", false, "").first())
        assertEquals(Rules.Ask.CONFIRM, Rules.ask(Element.names("", "", "", false, "delete button"), ""))
        // A step planned ahead needs the same names.
        val allow = FollowUp.Spot(5, "", 7, true, false, "Allow notifications", false, listOf("Allow notifications", "Allow notifications"))
        val call = ToolCall("b", "act", org.json.JSONObject().put("lines", org.json.JSONArray(listOf("click @\"Allow notifications\""))))
        val ahead = ToolCall("a", "act", org.json.JSONObject().put("lines", org.json.JSONArray(listOf("scroll down"))))
        assertNull(FollowUp.plan(call, ahead, listOf(FollowUp.Screen(listOf(allow), ""))))
    }

    /** A recycled row changes the name, which is what the press compares before it touches the switch. */
    @Test fun theNameFollowsTheRowNow() {
        fun nameOf(title: String, summary: String) = read(list(twoTargets(100, title, summary, false))).rows.single { it.control }.name!!
        assertEquals("Wi-Fi", nameOf("Wi-Fi", "Off").title)
        assertEquals("The summary may change", nameOf("Wi-Fi", "Off").title, nameOf("Wi-Fi", "Connecting").title)
        assertNotEquals(nameOf("Wi-Fi", "Off").title, nameOf("Bluetooth", "Off").title)
        assertNotEquals("A confirmed row must be whole", nameOf("Wi-Fi", "Off").about, nameOf("Wi-Fi", "Allow all").about)
    }

    @Test fun aVerifiedSwitchEndsTheTurnAlthoughItsRowChanged() {
        fun screen(on: Boolean, id: Int) = "app: com.android.settings\n" + lines(read(list(oneTarget(100, "Dark theme", if (on) "On until sunrise" else "Never on", on),
            twoTargets(250, "Wi-Fi", "Off", false)))).joinToString("\n") { it.replace("#2 ", "#$id ") } + "\n"
        fun closing(after: String) = StepResult.closing("click #2", org.json.JSONObject().put("ok", true).put("done", org.json.JSONArray().put("pressed"))
            .put("screen", after), screen(false, 2), true, "[silent]")
        assertEquals("Dark theme is on.", closing(screen(true, 9)))
        assertNull(closing(screen(false, 9)))
        assertNull("Two of that name", closing(screen(true, 9) + "#12 switch \"Dark theme\" on (1 2)\n"))
    }

    // ---- pictures and size ----

    /** The volume page of Android 17. */
    @Test fun aSliderThatSaysItIsInvisibleIsReadThroughItsThumb() {
        val slider = node(40, 160, 900, 260, node(400, 160, 500, 260) { kind = "android.widget.SeekBar"; desc = "Media volume"; percent = 53 }) {
            kind = "android.widget.SeekBar"; desc = "Media volume"; visible = false; clickable = true
        }
        assertTrue("slider \"Media volume\" 53%" in plain(node(0, 100, w, 300, text("Media volume", 40, 110), slider)))
        assertEquals("Other invisible parts stay hidden", emptyList<String>(), plain(node(0, 100, w, 300, text("Secret", 40, 110)) { visible = false }))
    }

    @Test fun anEmptyPlaceIsNoPicture() {
        val rows = arrayOf(text("One", 0, 1500), text("Two", 0, 1600), text("Three", 0, 1700))
        fun gaps(set: FakeNode.() -> Unit) = read(node(0, 0, w, h, node(0, 0, w, 1200) { important = true; set() }, *rows)).gaps()
        for (kind in listOf("android.view.ViewGroup", "android.widget.LinearLayout", "android.widget.ScrollView")) assertFalse(kind, gaps { this.kind = kind })
        assertFalse("An empty list", gaps { collection = true })
        assertTrue("A drawing", gaps { })
        assertTrue("A photo", gaps { kind = "android.widget.ImageView" })
    }

    /** A dialer as phones build it: named keys in frames, and a few buttons that only their id names. */
    private fun dialer(): FakeNode {
        val keys = "123456789*0#".mapIndexed { i, c ->
            val x = 50 + i % 3 * 300; val y = 800 + i / 3 * 200
            node(x, y, x + 250, y + 150, node(x, y, x + 250, y + 150, text("$c", x + 100, y + 20, x + 150, y + 80)) { clickable = true }) { clickable = true }
        }
        return node(0, 0, w, h, node(0, 500, w, 600) { editable = true; clickable = true; hint = "Number" }, *keys.toTypedArray(),
            button(50, 1700) { viewId = "com.dialer:id/dialpad_voice_call" }, button(450, 1700) { viewId = "com.dialer:id/dialpad_delete" },
            button(850, 1700) { viewId = "com.dialer:id/dialpad_overflow" })
    }

    private fun shade(): FakeNode {
        val notes = listOf("Sara" to "On my way", "البنك" to "كشف الحساب جاهز", "Backup" to "Finished").mapIndexed { i, (title, words) ->
            val y = 700 + i * 200
            node(0, y, w, y + 180, text(title, 100, y + 10), text(words, 100, y + 70), button(880, y + 10) { viewId = "android:id/expand_button" }) { clickable = true }
        }
        val tiles = listOf("Internet" to "Home", "Bluetooth" to "Off", "Flashlight" to "Off").mapIndexed { i, (name, state) -> toggle(50 + i * 300, 200) { desc = name; this.state = state } }
        return node(0, 0, w, h, *tiles.toTypedArray(), *notes.toTypedArray())
    }

    @Test fun picturesAreKeptForWhatOnlyAPictureShows() {
        for ((what, root) in mapOf("dialer" to dialer(), "shade" to shade())) {
            assertTrue("$what before", oldGaps(root))
            assertFalse(what, read(root).run { finish(); gaps() })
        }
        for (kind in listOf("com.google.android.gms.maps.MapView", "android.widget.VideoView", "android.view.SurfaceView", "android.webkit.WebView"))
            assertTrue(kind, read(node(0, 0, w, h, dialer(), node(0, 0, w, 900) { this.kind = kind })).gaps())
        assertTrue("A photo", read(node(0, 0, w, 900) { important = true }).gaps())
        assertTrue("Buttons that nothing names", read(node(0, 0, w, h, text("Game", 0, 0), button(0, 200), button(200, 200), button(400, 200))).gaps())
        // One button in its own box is one thing without words, not two.
        val boxed = node(0, 200, 120, 320, button(5, 205)) { clickable = true }
        val named = (1..4).map { button(0, 300 + it * 150, "Item $it") }.toTypedArray()
        assertFalse(read(node(0, 0, w, h, boxed, *named)).gaps())
    }

    private fun settings(rtl: Boolean): FakeNode {
        val rows = if (rtl) listOf("الواي فاي" to "متصل", "البلوتوث" to "مطفي", "نقطة الاتصال" to "مطفية", "وضع الطيران" to "مطفي", "توفير البيانات" to "مطفي")
            else listOf("Wi-Fi" to "Connected", "Bluetooth" to "Off", "Hotspot" to "Not sharing", "Airplane mode" to "Everything off", "Data Saver" to "Off for all apps")
        return node(0, 0, w, h, text(if (rtl) "الشبكة" else "Network", 40, 20) { heading = true }, list(*rows.mapIndexed { i, (title, summary) ->
            if (i < 3) twoTargets(100 + i * 150, title, summary, i == 0, rtl, i) else oneTarget(100 + i * 150, title, summary, false).apply { position = i }
        }.toTypedArray()) { total = 9; actions = listOf(NodeAction(android.R.id.accessibilityActionScrollDown, "")) })
    }

    private fun chat() = node(0, 0, w, h, button(0, 0, "Back"), text("Sara", 200, 20) { heading = true }, button(850, 0, "Call"),
        list(*(0..5).map { i -> node(0, 200 + i * 200, w, 380 + i * 200, text("Message number $i", 40, 210 + i * 200), text("•", 500, 300 + i * 200, 520), text("10:3$i", 540, 300 + i * 200)) }.toTypedArray()),
        node(0, 1800, 800, 1900) { editable = true; clickable = true; hint = "Message" }, button(850, 1800, "Send"))

    @Test fun ordinaryScreensDoNotGetLonger() {
        val sizes = mapOf("settings" to settings(false), "settings, Arabic" to settings(true), "chat" to chat(), "dialer" to dialer(), "shade" to shade()).mapValues { (_, root) ->
            old(root).sumOf { it.length + 1 } to lines(read(root)).sumOf { it.length + 1 }
        }
        println("Characters before and after: $sizes, total ${sizes.values.sumOf { it.first }} to ${sizes.values.sumOf { it.second }}")
        // The shade says more than before (what a tile is connected to, which button belongs to which note), and needs no picture for it.
        for ((name, size) in sizes - "shade") assertTrue("$name: $size", size.second <= size.first)
        assertTrue(sizes.values.sumOf { it.second } <= sizes.values.sumOf { it.first })
    }

    // ---- the lines as they were before, for the comparison only ----

    private fun oldRows(root: UiNode): List<Pair<UiNode, String>> {
        val out = ArrayList<Pair<UiNode, String>>()
        fun walk(n: UiNode, covered: Boolean) {
            if (!n.visible) return
            val own = ScreenText.own(n)
            if (n.clickable || n.editable || n.checkable || n.longClickable || n.scrollable || n.percent != null || own.isNotEmpty() && !covered) out += n to ScreenText.label(n)
            for (c in n.children) walk(c, covered || n.clickable && n.area.size * 2 < w.toLong() * h)
        }
        walk(root, false)
        return out
    }

    private fun old(root: UiNode) = oldRows(root).mapIndexed { i, (n, label) ->
        val kind = when { n.editable -> "field"; n.percent != null -> "slider"; n.checkable -> "switch"; n.clickable -> "button"; n.scrollable -> "list"; else -> "text" }
        "#${i + 1} $kind \"$label\"" + (if (n.checkable) if (n.checked) " on" else " off" else "") + " (${n.area.x * 1000 / w} ${n.area.y * 1000 / h})"
    }

    private fun oldGaps(root: UiNode): Boolean {
        val rows = oldRows(root)
        val pressable = rows.filter { (n, _) -> n.clickable && !n.editable && !n.scrollable }
        val nameless = pressable.count { (n, label) -> label.isEmpty() && rows.none { (o, l) -> l.isNotEmpty() && o != n && n.area.has(o.area.x, o.area.y) } }
        return nameless >= 3 || nameless > 0 && nameless * 4 >= pressable.size
    }
}
