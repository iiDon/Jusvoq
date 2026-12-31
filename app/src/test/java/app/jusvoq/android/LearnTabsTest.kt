package app.jusvoq.android

import app.jusvoq.android.OwnStep.By
import app.jusvoq.android.OwnStep.Kind
import app.jusvoq.android.WayScreen.Part
import app.jusvoq.android.WayTrail.Why
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. Tasks in apps whose page keeps its title: a selected tab or another layout is the proof, or nothing is learned. */
class LearnTabsTest {
    /** One page of an app. [words]: what it shows beside its tabs. [rows]: what can be pressed there, and where it leads. */
    private class Page(val words: List<String>, val tabs: List<String> = TABS, val rows: Map<String, String> = emptyMap(), val title: String = "Video", val view: String = "", val more: List<String> = emptyList())

    /** Opens where it was left, like most apps with tabs. */
    private class App(val pages: MutableMap<String, Page>, var at: String = "Home") : ReplayPhone {
        var clock = 0L
        val pressed = mutableListOf<String>()
        var badge = emptyMap<String, String>()
        /** A press on a tab does this instead. */
        var onTab: ((String) -> Unit)? = null
        var chosen = at
        var inner = "" // the selected tab of the second bar
        private var ids = 0

        private fun bar(tabs: List<String>, selected: String): List<Part> {
            val number = tabs.map(Titles::tab).sorted().hashCode()
            return tabs.map { t -> Part(tabs.hashCode() + tabs.indexOf(t), t + badge[t].orEmpty(), pressable = t != selected, tab = WayScreen.Tab(number, Titles.tab(t + badge[t].orEmpty()), t == selected)) }
        }
        fun shown(): WayScreen {
            val p = pages.getValue(at)
            val parts = bar(p.tabs, chosen) + (if (p.more.isEmpty()) emptyList() else bar(p.more, inner)) + p.rows.keys.mapIndexed { i, r -> Part(500 + i, r) }
            return WayScreen(APP, parts, p.words, page = p.title, view = p.view)
        }
        fun tap(part: Part) {
            pressed += part.title
            val p = pages.getValue(at)
            val tab = part.tab
            if (tab == null) { at = p.rows.getValue(part.title); chosen = if (at in p.tabs) at else chosen; return }
            val name = (p.tabs + p.more).first { Titles.tab(it) == tab.name && (it in p.tabs == (tab.bar == p.tabs.map(Titles::tab).sorted().hashCode())) }
            onTab?.let { return it(name) }
            if (name in p.tabs && tab.bar == p.tabs.map(Titles::tab).sorted().hashCode()) { at = name; chosen = name } else inner = name
        }
        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override suspend fun ready() {}
        override suspend fun open(line: String) { assertEquals("open \"$APP\"", line) }
        override suspend fun look() = shown().also { clock += 10 }
        override suspend fun press(part: Part) { tap(part) }
        override suspend fun reveal(title: String) = error("nothing to scroll")
    }

    private fun video(vararg changes: Pair<String, Page>) = mutableMapOf(
        "Home" to Page(listOf("Cats", "Rain")), "Shorts" to Page(listOf("Dance")), "Subscriptions" to Page(listOf("News")),
        "You" to Page(listOf("History", "Playlists"), rows = mapOf("Downloads" to "Downloads")),
        "Downloads" to Page(listOf("Saved videos"), view = "")).apply { putAll(changes) }

    private var reasons = mutableListOf<String>()

    /** What a model does: opens the app and presses these. Null when nothing can be learned. */
    private fun run(app: App, vararg titles: String, bar: List<String>? = null): List<OwnStep>? {
        val trail = WayTrail("show it") { reasons += it }
        trail.before(Lines.parse("open \"Video\""), null, app::shown)
        trail.after(app::shown)
        for (title in titles) {
            val part = app.shown().parts.first { it.title.startsWith(title) && (bar == null || it.tab?.bar == bar.map(Titles::tab).sorted().hashCode()) }
            trail.before(Command("click", Target.Ref(part.id)), part.title, app::shown)
            app.tap(part)
            trail.after(app::shown)
        }
        return trail.finish(app.shown())
    }

    private fun book() = WayBook(object : WayStore {
        var text: String? = null
        override fun read() = text
        override fun write(text: String?) { this.text = text }
    }) { 0 }

    private val place = WayPlace(1, "17", "en")
    /** The way after two runs, or null when they did not agree. */
    private fun learned(one: List<OwnStep>?, two: List<OwnStep>?): OwnWay? = book().run {
        for (steps in listOf(one, two)) add(OwnWay("k", "show it", place, checkNotNull(steps)))
        find("k")
    }
    private fun replay(way: OwnWay, app: App): String? = try { runBlocking { WayReplay.run(way, app) }; null } catch (e: HandedOver) { e.message }

    private fun why(expected: Why, steps: List<OwnStep>?) {
        assertNull(steps)
        assertTrue("$expected in $reasons", reasons.last().startsWith("not learned: $expected"))
    }

    // ---- 1. a selected tab ----

    @Test fun aTabIsLearnedAndPressedFromAnyStartingTab() {
        val way = learned(run(App(video()), "You"), run(App(video(), "Shorts"), "You"))!!
        assertEquals(listOf(Kind.OPEN, Kind.TAB), way.steps.map { it.kind })
        assertEquals(By.TAB, way.steps[1].by)
        for (start in listOf("Home", "Shorts", "Subscriptions")) {
            val app = App(video(), start)
            assertNull(start, replay(way, app))
            assertEquals(listOf("You"), app.pressed)
            assertEquals("You", app.at)
        }
        val there = App(video(), "You")
        assertNull(replay(way, there))
        assertEquals("already open", emptyList<String>(), there.pressed)
    }

    @Test fun withoutItsBarNothingIsPressed() {
        val way = learned(run(App(video()), "You"), run(App(video()), "You"))!!
        val player = App(video("Playing" to Page(listOf("A video"), tabs = emptyList(), rows = mapOf("You" to "Home"))), "Playing")
        assertTrue(replay(way, player)!!.let { "tabs that lead there" in it && "pressed nothing" in it })
        assertEquals("a row with the same name is no tab", emptyList<String>(), player.pressed)
        assertTrue("it does not wait long: ${player.clock}", player.clock < 1_500)
        // Another bar that also has this tab.
        val other = App(mutableMapOf("Home" to Page(listOf("x"), tabs = listOf("Home", "You", "Shop"))))
        assertNotNull(replay(way, other))
        assertEquals(emptyList<String>(), other.pressed)
    }

    /** Both pages have the same title and the same button, so only the selected tab tells them apart. */
    @Test fun aTaskWithoutATabStepNeedsTheTabItWasLearnedOn() {
        fun app(start: String) = App(video("Home" to Page(listOf("Cats"), rows = mapOf("Filter" to "Sheet")), "Shorts" to Page(listOf("Dance"), rows = mapOf("Filter" to "Sheet")),
            "Sheet" to Page(listOf("Date"), title = "Filters")), start)
        val way = learned(run(app("Home"), "Filter"), run(app("Home"), "Filter"))!!
        val same = app("Home")
        assertNull(replay(way, same))
        assertEquals(listOf("Filter"), same.pressed)
        val other = app("Shorts")
        assertTrue("pressed nothing" in replay(way, other)!!)
        assertEquals(emptyList<String>(), other.pressed)
        // Done once from each of them, it has worked from both.
        val both = learned(run(app("Home"), "Filter"), run(app("Shorts"), "Filter"))!!
        for (start in listOf("Home", "Shorts")) assertNull(start, replay(both, app(start)))
    }

    @Test fun whatAppsAddToATabIsNotItsName() {
        val names = mapOf("Inbox" to listOf("", ", 3 new", ", 12 unread", ": New content is available"), "البريد" to listOf("", "، ٣ رسائل جديدة"))
        for ((name, badges) in names) for (badge in badges) {
            val pages = { mutableMapOf("Home" to Page(listOf("a"), listOf("Home", name)), name to Page(listOf("b"), listOf("Home", name))) }
            val first = App(pages())
            val second = App(pages()).apply { this.badge = mapOf(name to badge) }
            val way = learned(run(first, name), run(second, name))
            assertNotNull("$name$badge", way)
            val app = App(pages()).apply { this.badge = mapOf(name to badge) }
            assertNull(replay(way!!, app))
            assertEquals(1, app.pressed.size)
        }
        for ((label, name) in listOf("Updates (12)" to "Updates", "Chats, 99+" to "Chats", "الدردشات (٣)" to "الدردشات", "Top 10" to "Top 10", "(3)" to "(3)")) assertEquals(label, Titles.key(name), Titles.tab(label))
        assertEquals("tab names that only differ in the note are not told apart", Titles.tab("Work: Inbox"), Titles.tab("Work: Sent"))
        why(Why.NOT_ALONE, run(App(mutableMapOf("Home" to Page(listOf("a"), listOf("Home", "Work: Inbox", "Work: Sent")), "Work: Inbox" to Page(listOf("b")))), "Work: Inbox"))
    }

    @Test fun twoBarsDoNotAnswerForEachOther() {
        val top = listOf("All", "You", "Mixes")
        fun app(start: String = "Home") = App(mutableMapOf("Home" to Page(listOf("Cats"), more = top), "You" to Page(listOf("History"), more = top),
            "Shorts" to Page(listOf("Dance"), more = top)), start).apply { inner = "All" }
        val way = learned(run(app(), "You", bar = TABS), run(app(), "You", bar = TABS))!!
        val phone = app("Shorts")
        assertNull(replay(way, phone))
        assertEquals("the tab below, not the one above", "You" to "All", phone.chosen to phone.inner)
        // The press selects the tab of the other bar only.
        why(Why.NO_PROOF, run(app().apply { onTab = { inner = "You" } }, "You", bar = TABS))
        val wrong = app("Shorts").apply { onTab = { inner = "You" } }
        assertTrue("no proof that it worked" in replay(way, wrong)!!)
        assertEquals("never twice", 1, wrong.pressed.size)
    }

    @Test fun aTabThatOnlyLightsUpIsNoProof() {
        val lights = { app: App -> app.apply { onTab = { chosen = it } } }
        why(Why.TAB_IS_EMPTY, run(lights(App(video())), "You"))
        why(Why.NO_PROOF, run(App(video()).apply { onTab = {} }, "You"))
        why(Why.TAB_WAS_OPEN, run(App(video(), "You"), "You"))
        val way = learned(run(App(video()), "You"), run(App(video()), "You"))!!
        for (app in listOf(lights(App(video())), App(video()).apply { onTab = {} })) {
            assertTrue("no proof that it worked" in replay(way, app)!!)
            assertEquals(1, app.pressed.size)
        }
    }

    /** Opening alone would look the same as opening on the right tab, because the page keeps its title. */
    @Test fun anAppThatHappenedToOpenOnTheRightTabTeachesNoShorterWay() {
        val way = learned(run(App(video(), "You")), run(App(video(), "You")))!!
        assertNull(replay(way, App(video(), "You")))
        assertNotNull("not on another tab", replay(way, App(video(), "Home")))
        assertNull("one run with the tab and one without are not the same", learned(run(App(video()), "You"), run(App(video(), "You"))))
    }

    // ---- 2. other proofs ----

    @Test fun anotherLayoutIsProofWhereTheTitleStays() {
        fun app(start: String = "Home") = App(video("You" to Page(listOf("History"), rows = mapOf("Downloads" to "Downloads"), view = "account_page"),
            "Downloads" to Page(listOf("Saved videos"), view = "downloads_page")), start)
        val way = learned(run(app(), "You", "Downloads"), run(app("Shorts"), "You", "Downloads"))!!
        assertEquals(listOf(null, By.TAB, By.VIEW), way.steps.map { it.by })
        val phone = app("Subscriptions")
        assertNull(replay(way, phone))
        assertEquals(listOf("You", "Downloads"), phone.pressed)
        // The same row leads to a page with another layout now.
        val changed = app().apply { pages["Downloads"] = Page(listOf("Sign in"), view = "login_page") }
        assertTrue("no proof that it worked" in replay(way, changed)!!)
    }

    @Test fun lookAlikePagesAreNotLearned() {
        for (view in listOf("", "same_page")) {
            fun app() = App(video("You" to Page(listOf("History"), rows = mapOf("Downloads" to "Downloads"), view = view), "Downloads" to Page(listOf("Saved videos"), view = view)))
            why(Why.NO_PROOF, run(app(), "You", "Downloads"))
        }
        // One page of the two has no layout name: that can be a page that is still loading.
        why(Why.NO_PROOF, run(App(video("Downloads" to Page(listOf("Saved videos"), view = "downloads_page"))), "You", "Downloads"))
    }

    @Test fun aNameThatChangesByItselfIsContent() {
        // The heading of the page is the title of a video.
        fun app(video: String) = App(video("You" to Page(listOf("History"), title = video)))
        val way = learned(run(app("Cats at night"), "You"), run(app("Rain sounds"), "You"))!!
        assertNull("the tab is proof enough", way.steps[1].after.page)
        assertNull(replay(way, app("Something else")))
        // Without a tab nothing is left.
        fun plain(title: String) = App(mutableMapOf("Home" to Page(listOf("a"), emptyList(), mapOf("Open" to "x")), "x" to Page(listOf("b"), emptyList(), title = title)))
        assertNull(learned(run(plain("Cats at night"), "Open"), run(plain("Rain sounds"), "Open")))
        assertNotNull(learned(run(plain("Library"), "Open"), run(plain("Library"), "Open")))
    }

    @Test fun nothingOfAPageIsKeptInWords() {
        var text: String? = null
        val book = WayBook(object : WayStore {
            override fun read() = text
            override fun write(value: String?) { text = value }
        }) { 0 }
        fun app() = App(video("You" to Page(listOf("History"), title = "Sara Ali", rows = mapOf("Downloads" to "Downloads"), view = "account_page"), "Downloads" to Page(listOf("Holiday video"), view = "downloads_page")))
        repeat(2) { book.add(OwnWay("k", "show it", place, checkNotNull(run(app(), "You", "Downloads")))) }
        for (word in listOf("Sara", "Holiday", "History", "Shorts", "Subscriptions", "account_page")) assertFalse(word, word in text!!)
        assertEquals("it survives", book.find("k"), WayBook(object : WayStore {
            override fun read() = text
            override fun write(value: String?) {}
        }).find("k"))
    }

    // ---- 4. why not ----

    @Test fun everyReasonIsACodeWithoutWords() {
        val app = App(video())
        run(app, "You", "Downloads")
        val trail = WayTrail("show my secret page") { reasons += it }
        trail.before(Lines.parse("click #1"), "Secret", app::shown)
        trail.spoil(Why.CORRECTED)
        assertEquals("once for each run", 2, reasons.size)
        assertEquals("not learned: NO_PROOF after 3 steps, last CLICK", reasons[0])
        assertEquals("not learned: STARTED_ELSEWHERE after 0 steps", reasons[1])
        for (reason in reasons) for (word in listOf("You", "Downloads", "Secret", "secret", "Video", APP)) assertFalse(word in reason)
        val ways = OwnWays(book(), { true }, { place }, app::shown, { reasons += it }) { _, _ -> }
        assertNull(ways.trail("what is this"))
        assertEquals("not learned: SENTENCE", reasons.last())
        app.at = "Home"; app.chosen = "Home"
        repeat(2) {
            val good = ways.trail("show my account page")!!
            good.before(Lines.parse("open \"Video\""), null, app::shown)
            good.after(app::shown)
            ways.learn(good, "Done.")
        }
        assertEquals("run kept: OPEN, known now", reasons.last())
    }

    // ---- what is a tab ----

    private fun node(l: Int, t: Int, r: Int, b: Int, vararg kids: FakeNode, set: FakeNode.() -> Unit = {}) = FakeNode(Area(l, t, r, b), kids.toList()).apply(set)
    private fun item(i: Int, name: String, on: Boolean = false, top: Int = 1_850, set: FakeNode.() -> Unit = {}) =
        node(i * 200, top, i * 200 + 200, top + 100) { clickable = !on; selected = on; desc = name; set() }
    private fun tabs(vararg roots: FakeNode): Map<String, WayScreen.Tab> = ScreenText(1_000, 2_000).run {
        roots.forEach { add(it) }
        finish()
        tabs().entries.associate { it.key.label to it.value }
    }
    private fun screen(vararg kids: FakeNode) = node(0, 0, 1_000, 2_000, *kids)
    private fun bar(vararg items: FakeNode, set: FakeNode.() -> Unit = {}) = node(0, items[0].area.top, 1_000, items[0].area.bottom, *items, set = set)

    @Test fun aRowOfNamesWithOneSelectedIsABar() {
        val found = tabs(screen(bar(item(0, "Home", true), item(1, "Shorts"), item(2, "You, 2 new"))))
        assertEquals(setOf("Home", "Shorts", "You, 2 new"), found.keys)
        assertEquals(listOf("home"), found.values.filter { it.selected }.map { it.name })
        assertEquals("the same bar with another selection and badge", found.values.first().bar,
            tabs(screen(bar(item(0, "Home"), item(1, "Shorts, 9 new"), item(2, "You", true)))).values.first().bar)
        // The app marks the picture inside instead.
        val inner = bar(node(0, 1_850, 200, 1_950, node(50, 1_860, 150, 1_940) { selected = true }) { clickable = true; desc = "Home" }, item(1, "You"))
        assertTrue(tabs(screen(inner)).getValue("Home").selected)
        val two = tabs(screen(bar(item(0, "All", true, 200), item(1, "Mixes", top = 200)), bar(item(0, "Home", true), item(1, "You"))))
        assertEquals("two bars", 2, two.values.map { it.bar }.distinct().size)
    }

    @Test fun everythingElseWithASelectionIsNot() {
        val none = emptyMap<String, WayScreen.Tab>()
        assertEquals("chips that scroll can be anybody's words", none, tabs(screen(bar(item(0, "Cats", true), item(1, "Rain")) { scrollable = true; sideways = true })))
        assertEquals("nor inside a page that scrolls", none, tabs(screen(node(0, 0, 1_000, 2_000, bar(item(0, "Day", true), item(1, "Week"))) { scrollable = true })))
        assertEquals("a list with a selected row", none, tabs(screen(node(0, 0, 1_000, 600, *Array(3) { i ->
            node(0, i * 200, 1_000, i * 200 + 200) { clickable = true; selected = i == 1; desc = "Chat $i" } }))))
        assertEquals("nothing selected", none, tabs(screen(bar(item(0, "Reply"), item(1, "Forward")))))
        assertEquals("two selected", none, tabs(screen(bar(item(0, "Bold", true), item(1, "Italic", true), item(2, "List")))))
        assertEquals("too many", none, tabs(screen(bar(*Array(8) { i -> node(i * 100, 0, i * 100 + 100, 100) { clickable = true; selected = i == 0; desc = "$i" } }))))
        assertEquals("one alone", none, tabs(screen(bar(item(0, "Home", true)))))
    }

    @Test fun theLayoutIsTheNamesOfTheLargePartsOnce() {
        fun view(vararg kids: FakeNode) = ScreenText(1_000, 2_000).run { add(screen(*kids).apply { viewId = "android:id/content" }); finish(); view }
        fun part(id: String, vararg kids: FakeNode) = node(0, 0, 1_000, 1_800, *kids) { viewId = "app.video:id/$id" }
        assertEquals("downloads_page/downloads_list", view(part("downloads_page", part("downloads_list"))))
        assertEquals("holds every page", "", view(part("fragment_container")))
        assertEquals("the same for all", "", view(part("0_resource_name_obfuscated")))
        assertEquals("twice is not unique", "", view(part("pane"), part("pane")))
        assertEquals("a small part", "", view(node(0, 0, 1_000, 200) { viewId = "app.video:id/toolbar" }))
    }

    private companion object {
        const val APP = "app.video"
        val TABS = listOf("Home", "Shorts", "Subscriptions", "You")
    }
}
