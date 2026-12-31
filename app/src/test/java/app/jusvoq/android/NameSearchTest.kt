package app.jusvoq.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. The exact title is looked for on every page before a similar one is offered. Nothing here can press. */
class NameSearchTest {
    /** [held]: names further down that the page already holds. */
    private open class Pages(vararg val all: List<String>, val held: List<String> = emptyList(), val target: String = "", override val sideways: Boolean = false) : NamePages {
        var at = 0
        var looks = 0
        var downs = 0
        var ups = 0
        var others = 0
        var sees = -1
        override fun now() = 0L
        override suspend fun names() = all[at].also { looks++ }
        override suspend fun jump() = (target in held).also { if (it) at = all.indexOfFirst { page -> target in page } }
        override suspend fun other(page: Int) = sees.also { others++ }
        override suspend fun next() = (at < all.lastIndex).also { if (it) { at++; downs++ } }
        override suspend fun back() = (at > 0).also { if (it) { at--; ups++ } }
    }

    private fun run(pages: Pages, target: String, most: Int = NameSearch.ALL, exact: Boolean = false, atOnce: Boolean = false) =
        runBlocking { NameSearch.run(target, most, exact, atOnce, pages) }

    @Test fun theExactNameFurtherDownComesBeforeASimilarOneHere() {
        for ((target, similar) in listOf("العائلة" to "العائلة الكبيرة", "Family" to "Family trip")) {
            val pages = Pages(listOf("Work", similar), listOf("Ali"), listOf("Sara", "$target · see you"))
            assertEquals(NameSearch.Exact(1), run(pages, target))
            assertEquals(2, pages.downs)
            assertEquals("a similar name needs no picture", 0, pages.others)
        }
    }

    @Test fun onlyThenTheSimilarOneIsOfferedAndItIsBackOnTheScreen() {
        val pages = Pages(listOf("Work", "العائلة الكبيرة"), listOf("Ali"), listOf("Sara · عند العائلة"))
        assertEquals("a name counts more than a message", NameSearch.Similar(listOf("العائلة الكبيرة"), 1), run(pages, "العائلة"))
        assertEquals(2, pages.downs)
        assertEquals(2, pages.ups)
        val two = Pages(listOf("Family trip", "Family photos"), listOf("Ali"))
        assertEquals(NameSearch.Similar(listOf("Family trip", "Family photos"), -1), run(two, "Family"))
        assertEquals("not offered to a caller that wants the exact one", NameSearch.None, run(Pages(listOf("Family trip")), "Family", exact = true))
    }

    @Test fun theSearchKeepsItsLimitAndStopsWhereTheListEnds() {
        val long = Pages(*(0..20).map { listOf("Item $it") }.toTypedArray())
        assertEquals(NameSearch.None, run(long, "Family", most = NameSearch.DOWN))
        assertEquals(NameSearch.DOWN, long.downs)
        assertEquals("a picture is only asked for the caller's own reasons", NameSearch.DOWN + 1, long.others)
        val short = Pages(listOf("A"), listOf("B"))
        run(short, "Family")
        assertEquals(1, short.downs)
        val still = Pages(listOf("A"), listOf("A"), listOf("Family"))
        assertEquals("the same page again is its end", NameSearch.None, run(still, "Family"))
        assertEquals(NameSearch.Exact(0), run(Pages(listOf("A"), listOf("A"), listOf("Family"), sideways = true), "Family"))
        val guide = Pages(listOf("Family trip"), listOf("Family"))
        assertEquals(NameSearch.Similar(listOf("Family trip"), 0), run(guide, "Family", most = 0))
        assertEquals(0, guide.downs)
    }

    @Test fun whatThePageHoldsIsReachedInOneStep() {
        val pages = Pages(listOf("Family trip"), listOf("Ali"), listOf("Family"), held = listOf("Family"), target = "Family")
        assertEquals(NameSearch.Exact(0), run(pages, "Family"))
        assertEquals(0, pages.downs)
        assertEquals(2, pages.looks)
    }

    @Test fun twoExactOnesAreAQuestionAndACountIsNoOtherName() {
        assertEquals(NameSearch.Several, run(Pages(listOf("Family · hi", "Family · bye")), "Family"))
        assertEquals(NameSearch.Exact(1), run(Pages(listOf("Inbox zero", "Inbox, 3 unread")), "Inbox"))
        assertEquals(NameSearch.None, run(Pages(emptyList()), "Family"))
    }

    @Test fun aLookIsNotSearchedPageByPage() {
        val icon = Pages(listOf("Settings icon large"), listOf("Settings icon"))
        assertEquals(NameSearch.Similar(listOf("Settings icon large"), 0), run(icon, "settings icon", atOnce = true))
        assertEquals(0, icon.downs)
        assertEquals(NameSearch.Other(0), run(Pages(listOf("x")).apply { sees = 0 }, "gear icon", atOnce = true))
    }

    // ---- long lists ----

    /**
     * A list of [items] with [VISIBLE] on the screen under a title bar. A page costs [PAGE] ms and a jump [JUMP], which are assumed.
     * [loaded]: how many it has at first, [chunk]: how many come when its end is reached. [endless]: it makes up more.
     */
    private class Phone(val items: MutableList<String>, val jumps: Boolean = false, val positions: Boolean = jumps, var at: Int = 0, var loaded: Int = items.size,
        val chunk: Int = 0, val endless: Boolean = false, val gate: Long = Long.MAX_VALUE) : NamePages {
        var clock = 0L
        var pagings = 0
        var straight = 0
        var returned = 0L
        val reached get() = clock
        private fun size() = loaded
        private fun range() = at until minOf(at + VISIBLE, size())
        private val loading get() = loaded < items.size || endless
        override fun now() = clock
        override suspend fun names(): List<String> {
            clock += READ
            if (clock > gate) throw ActionFailed("Request changed.")
            return listOf("Contacts") + range().map(items::get)
        }
        override fun list() = NameList(range().map { NameRow(Titles.of(items[it]), it.takeIf { positions }) }, if (positions) size() else 0, jumps, loading, at > 0)
        private fun end() = maxOf(size() - VISIBLE, 0)
        override suspend fun next(): Boolean {
            if (at >= end()) return false
            clock += PAGE; pagings++
            at = minOf(at + VISIBLE - 1, end())
            return true
        }
        override suspend fun back(): Boolean {
            if (at == 0) return false
            clock += PAGE; pagings++
            at = maxOf(at - VISIBLE + 1, 0)
            return true
        }
        override suspend fun goTo(position: Int): Boolean { check(jumps); clock += JUMP; straight++; at = minOf(position, end()); return true }
        override suspend fun more(): Boolean {
            clock += 300
            if (endless) repeat(chunk) { items += word(items.size) }
            loaded = minOf(loaded + chunk, items.size)
            return true
        }
        val screen get() = range().map(items::get)
    }

    private var trip: NameSearch.Trip? = null
    private fun search(phone: Phone, target: String, most: Int = NameSearch.ALL, exact: Boolean = false) =
        runBlocking { NameSearch.run(target, most, exact, false, phone) { trip = it } }

    private companion object {
        const val VISIBLE = 12
        const val PAGE = 450L
        const val JUMP = 100L
        const val READ = 10L
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"
        /** Without a digit, all different, and in no order. */
        fun word(i: Int): String { var n = i * 7919 + 13; return buildString { repeat(5) { append(LETTERS[n % 26]); n = n / 26 + n % 17 * 31 } }.replaceFirstChar(Char::uppercase) + LETTERS[i % 26] + LETTERS[i / 26 % 26] + LETTERS[i / 676 % 26] }
        fun latin(n: Int) = List(n) { word(it) }
        private const val ARABIC = "ابتجحخدرزسشصعغفقكلمنهوي"
        fun arabic(n: Int) = List(n) { i -> buildString { var k = i * 7919 + 13; repeat(4) { append(ARABIC[k % 23]); k = k / 23 + k % 13 * 29 }; append(ARABIC[i % 23]); append(ARABIC[i / 23 % 23]) } }
        fun sortedArabic(n: Int) = arabic(n).filter { !it.startsWith("ال") }.sortedWith(compareBy { name -> name.map { 'a' + ARABIC.indexOf(it) }.joinToString("") })
    }

    @Test fun everyNameOfAListIsFoundWhereverItIs() {
        for (n in listOf(30, 200, 1000)) for (jumps in listOf(true, false)) for (sorted in listOf(true, false)) for (names in listOf(latin(n), arabic(n))) {
            val list = if (!sorted) names else if (names[0][0] in 'A'..'Z') names.sorted() else sortedArabic(n)
            for (i in list.indices step maxOf(1, list.size / 23)) {
                if (i > if (jumps) (if (sorted) n else 800) else 150) continue // as far as the time goes
                val phone = Phone(list.toMutableList(), jumps)
                assertTrue("$n $jumps $sorted $i ${list[i]}", search(phone, list[i]) is NameSearch.Exact)
                assertTrue(list[i] in phone.screen)
            }
        }
    }

    @Test fun theTimeHasAnEndAndTheSameSearchGoesOn() {
        val list = latin(1000)
        val phone = Phone(list.toMutableList())
        assertEquals(NameSearch.None, search(phone, list[330]))
        assertEquals(NameSearch.Ended.TIME, trip!!.ended)
        assertTrue("${phone.clock}", phone.clock in 8_000..8_600)
        assertTrue("it stays there: ${trip!!.told()}", phone.at > 150 && "continues from here" in trip!!.told())
        phone.clock = 0
        assertTrue(search(phone, list[330]) is NameSearch.Exact)
        val feed = Phone(latin(40).toMutableList(), chunk = 20, endless = true)
        assertEquals(NameSearch.None, search(feed, "Family"))
        assertEquals("a feed", NameSearch.Ended.TIME, trip!!.ended)
        assertTrue(feed.clock < 8_900)
        val jumping = Phone(latin(40).toMutableList(), jumps = true, chunk = 20, endless = true)
        assertEquals(NameSearch.None, search(jumping, "Family"))
        assertEquals(NameSearch.Ended.TIME, trip!!.ended)
        assertTrue("${jumping.clock}", jumping.clock < 8_900)
    }

    @Test fun aListThatLoadsWhileItMovesIsSeenToItsEnd() {
        for (jumps in listOf(true, false)) {
            val list = latin(120)
            val phone = Phone(list.toMutableList(), jumps, loaded = 30, chunk = 30)
            assertTrue("$jumps", search(phone, list[110]) is NameSearch.Exact)
            val none = Phone(list.toMutableList(), jumps, loaded = 30, chunk = 30)
            assertEquals(NameSearch.None, search(none, "Family"))
            assertTrue(trip!!.whole && trip!!.ended == NameSearch.Ended.END)
            assertEquals("120 and the title", 121, trip!!.names)
        }
    }

    @Test fun aSortedListSaysEarlyThatTheNameIsMissing() {
        for ((list, target) in listOf(latin(1000).sorted() to "Mmmfamily", sortedArabic(1000) to "ممعمر")) {
            val phone = Phone(list.toMutableList(), jumps = true)
            assertEquals(NameSearch.None, search(phone, target, exact = true))
            assertEquals(NameSearch.Ended.SORTED, trip!!.ended)
            assertTrue("$target ${phone.straight}", phone.straight <= 12 && phone.clock < 1_500)
            assertEquals("and the list is back where it was", 0, phone.at)
            val paged = Phone(list.toMutableList())
            assertEquals(NameSearch.None, search(paged, if (target[0] in 'A'..'Z') "Aamfamily" else "اابرار", exact = true))
            assertEquals(NameSearch.Ended.SORTED, trip!!.ended)
            assertEquals("never fewer screens than before", NameSearch.DOWN, paged.pagings)
        }
    }

    @Test fun theOrderIsNotBelievedWithoutProof() {
        // Favourites stand above, sorted by themselves, and the wanted name comes only below.
        val rest = latin(300).sorted()
        val list = listOf("Create new contact", "My profile") + rest.filterIndexed { i, _ -> i % 20 == 0 } + rest
        for (jumps in listOf(true, false)) for (i in listOf(30, 60, 100)) assertTrue("$jumps $i", search(Phone(list.toMutableList(), jumps), list[i]) is NameSearch.Exact)
        // One row that breaks the order, a footer, and names in a sorting of their own.
        val odd = rest.toMutableList().apply { add(120, "Zzz") }
        assertTrue(search(Phone(odd.toMutableList(), jumps = true), odd[119]) is NameSearch.Exact)
        assertTrue(search(Phone(odd.toMutableList(), jumps = true), "Zzz") is NameSearch.Exact)
        val footer = (rest + "Add an account").toMutableList()
        assertTrue(search(Phone(footer, jumps = true), rest[200]) is NameSearch.Exact)
        val descending = rest.reversed().toMutableList()
        assertTrue(search(Phone(descending, jumps = true), rest[10]) is NameSearch.Exact)
        // "Item 10" stands before "Item 9" for one app and after it for another.
        val numbers = (1..120).map { "Item $it" }.toMutableList()
        assertTrue(search(Phone(numbers, jumps = true), "Item 100") is NameSearch.Exact)
    }

    /** Google Contacts: a letter above each group without a position, and the letter of the first row stays on the screen and is read last. */
    @Test fun theLettersAboveTheGroupsAreNotNames() {
        val list = latin(300).sorted()
        fun lettered(phone: Phone) = object : NamePages by phone {
            override fun list(): NameList {
                val now = phone.list()
                var letter = now.rows.first().title.take(1)
                val rows = now.rows.flatMap { row -> (if (row.title.take(1) == letter) emptyList() else listOf(NameRow(row.title.take(1), null))).plus(row).also { letter = row.title.take(1) } }
                return NameList(rows + NameRow(now.rows.first().title.take(1), null), now.total, now.jumps, now.loading, now.up)
            }
        }
        val phone = Phone(list.toMutableList(), positions = true)
        assertEquals(NameSearch.None, runBlocking { NameSearch.run("Hhhfamily", NameSearch.ALL, true, false, lettered(phone)) { trip = it } })
        assertEquals(NameSearch.Ended.SORTED, trip!!.ended)
        assertTrue("${phone.clock}", phone.clock < 6_000)
        for (i in list.indices step 9) if (i < 150) {
            val other = Phone(list.toMutableList(), positions = true)
            assertTrue(list[i], runBlocking { NameSearch.run(list[i], NameSearch.ALL, false, false, lettered(other)) } is NameSearch.Exact)
        }
    }

    /** Android can hand out the rows of the old place for a moment after a jump. */
    @Test fun theRowsOfTheOldPlaceAreNotTakenForTheNewOnes() {
        for (sorted in listOf(true, false)) for (late in 1..2) {
            val list = if (sorted) latin(300).sorted() else latin(300)
            fun lagging(phone: Phone) = object : NamePages by phone {
                private var old = phone.at
                private var left = 0
                private suspend fun <T> shown(read: suspend () -> T): T {
                    if (left <= 0) return read()
                    val now = phone.at
                    phone.at = old
                    return read().also { phone.at = now }
                }
                override suspend fun goTo(position: Int): Boolean { old = phone.at; left = late; return phone.goTo(position) }
                override suspend fun names() = shown { phone.names() }
                override fun list(): NameList { val now = phone.at; if (left > 0) phone.at = old; return phone.list().also { phone.at = now } }
                override suspend fun again() { left--; phone.clock += 40 }
            }
            for (i in list.indices step 13) {
                val phone = Phone(list.toMutableList(), jumps = true)
                assertTrue("$sorted $late $i", runBlocking { NameSearch.run(list[i], NameSearch.ALL, false, false, lagging(phone)) } is NameSearch.Exact)
                assertTrue(list[i] in phone.screen)
            }
            val similar = Phone((list + "Family Group").let { if (sorted) it.sorted() else it }.toMutableList(), jumps = true)
            val found = runBlocking { NameSearch.run("Family", NameSearch.ALL, false, false, lagging(similar)) } as NameSearch.Similar
            assertTrue("it is on the screen again", found.index >= 0 && "Family Group" in similar.screen)
            if (!sorted) {
                val none = Phone(list.toMutableList(), jumps = true)
                assertEquals(NameSearch.None, runBlocking { NameSearch.run("Family", NameSearch.ALL, false, false, lagging(none)) { trip = it } })
                assertEquals("all 300 and the title", 301, trip!!.names)
            }
        }
        // It never shows the new place: then it is not believed that anything there was seen.
        val stuck = Phone(latin(100).toMutableList(), jumps = true)
        val never = object : NamePages by stuck { override suspend fun goTo(position: Int) = true.also { stuck.clock += 100 } }
        assertTrue(runBlocking { NameSearch.run(stuck.items[90], NameSearch.ALL, false, false, never) } is NameSearch.Exact)
    }

    /** Rows show [text] until [late] ms after they came onto the screen. With [never] these stay like that. */
    private class Slow(val phone: Phone, val late: Long, val text: String = "…", val never: Set<Int> = emptySet()) : NamePages by phone {
        private val since = HashMap<Int, Long>()
        private fun shown() = phone.screen.mapIndexed { i, name ->
            val at = phone.at + i
            if (at in never || phone.clock - since.getOrPut(at) { phone.clock } < late) text else name
        }
        override suspend fun names(): List<String> { val title = phone.names().first(); return listOf(title) + shown() }
        override fun list(): NameList { val now = phone.list(); return NameList(shown().mapIndexed { i, name -> NameRow(name, now.rows[i].position) }, now.total, now.jumps, now.loading, now.up) }
        override suspend fun again() { phone.clock += 40 }
    }

    @Test fun rowsThatStillLoadTheirNamesAreNotRead() {
        for (text in listOf("…", "...", "Loading", "جار التحميل")) for (sorted in listOf(true, false)) {
            val list = latin(60).let { if (sorted) it.sorted() else it }
            for (i in listOf(0, 20, 45, 59)) {
                val slow = Slow(Phone(list.toMutableList(), jumps = true), late = 300, text)
                assertTrue("$text $sorted $i", runBlocking { NameSearch.run(list[i], NameSearch.ALL, true, false, slow) } is NameSearch.Exact)
            }
            val slow = Slow(Phone(list.toMutableList(), jumps = true), late = 300, text)
            assertEquals(NameSearch.None, runBlocking { NameSearch.run("Mmmfamily", NameSearch.ALL, true, false, slow) { trip = it } })
            assertEquals(0, trip!!.unread)
            assertTrue(sorted || trip!!.whole)
        }
    }

    @Test fun aListWithUnreadRowsIsNeverTheWholeList() {
        for (jumps in listOf(true, false)) for (sorted in listOf(true, false)) {
            val list = latin(60).let { if (sorted) it.sorted() else it }
            val all = Slow(Phone(list.toMutableList(), jumps), late = Long.MAX_VALUE)
            assertEquals(NameSearch.None, runBlocking { NameSearch.run(list[30], NameSearch.ALL, true, false, all) { trip = it } })
            assertFalse(trip!!.whole)
            assertTrue(trip!!.told(), "whole" !in trip!!.told() && trip!!.unread > 0)
            assertTrue("it does not wait on every screen: ${all.phone.clock}", all.phone.clock < 5_000)
            // Only the wanted one is missing, and the rest of the list is sorted around it.
            val one = Slow(Phone(list.toMutableList(), jumps), late = 0, never = setOf(30))
            assertEquals(NameSearch.None, runBlocking { NameSearch.run(list[30], NameSearch.ALL, true, false, one) { trip = it } })
            assertFalse("$jumps $sorted: ${trip!!.told()}", trip!!.whole || trip!!.ended == NameSearch.Ended.SORTED && jumps)
        }
    }

    @Test fun namesThatComeLaterAreReadInTheSecondLook() {
        val list = latin(60)
        val slow = Slow(Phone(list.toMutableList(), jumps = true), late = 1_500)
        assertTrue(runBlocking { NameSearch.run(list[30], NameSearch.ALL, true, false, slow) } is NameSearch.Exact)
    }

    @Test fun aNameThatIsThereManyTimesIsNoPlaceholderWhenItIsWanted() {
        val rows = List(8) { NameRow("Mum", it) } + NameRow("Ali", 8)
        assertEquals(setOf("Mum"), Placeholder.of(rows, "Ali"))
        assertEquals(emptySet<String>(), Placeholder.of(rows, "mum"))
        assertEquals(emptySet<String>(), Placeholder.of(listOf(NameRow("Ali", 0), NameRow("Ali", 1)), "Omar"))
        assertEquals(setOf("…", ""), Placeholder.of(listOf(NameRow("…", 0), NameRow("Ali", 1), NameRow("", 2)), "Omar"))
    }

    @Test fun afterASortedMissTheListIsBackWhereItWas() {
        val phone = Phone(latin(300).sorted().toMutableList(), jumps = true, at = 40)
        assertEquals(NameSearch.None, search(phone, "Mmmfamily"))
        assertEquals(NameSearch.Ended.SORTED, trip!!.ended)
        assertEquals(40, phone.at)
    }

    /** Two Arabic favourites that happen to be in order prove nothing about the Arabic names after the Latin ones. */
    @Test fun favouritesInAnotherScriptProveNothing() {
        val arabic = sortedArabic(80)
        for (jumps in listOf(true, false)) for (positions in listOf(true, jumps)) for (favourites in listOf(listOf(arabic[3], arabic[70]), listOf(arabic[3]), listOf(arabic[70]))) {
            val list = favourites + latin(110).sorted() + arabic
            for (i in listOf(5, 20, 30)) {
                val phone = Phone(list.toMutableList(), jumps, positions)
                assertTrue("$jumps $positions ${favourites.size} $i", search(phone, arabic[i]) is NameSearch.Exact)
            }
        }
    }

    @Test fun arabicAndLatinNamesInOneList() {
        val latin = latin(200).sorted()
        val arabic = sortedArabic(200)
        for (list in listOf(latin + arabic, arabic + latin)) for (target in listOf(latin[3], latin[150], arabic[2], arabic[100])) {
            val phone = Phone(list.toMutableList(), jumps = true)
            assertTrue(target, search(phone, target) is NameSearch.Exact)
            assertTrue("$target ${phone.straight}", phone.straight <= 14)
        }
    }

    @Test fun onlyLettersEverySortingAgreesOnAreCompared() {
        for ((a, b) in listOf("Ali" to "Basma", "ali" to "Basma", "Ali" to "Ali Omar", "أحمد" to "بدر", "آمنة" to "بدر", "سارة" to "عمر", "علي" to "عمر"))
            { assertEquals("$a $b", -1, NameOrder.order(a, b)); assertEquals("$b $a", 1, NameOrder.order(b, a)) }
        for ((a, b) in listOf("Ali Z" to "Alia", "José" to "Josf", "سارة" to "ساري", "مؤمن" to "موسى", "Item 2" to "Item 10", "العائلة" to "بدر", "The Who" to "Umma", "علي" to "Ali", "★ Ali" to "Basma"))
            assertNull("$a $b", NameOrder.order(a, b))
        assertEquals("both have the article", -1, NameOrder.order("العائلة", "القمر"))
    }

    @Test fun aSearchThatBeginsAtTheEndLooksUpwards() {
        val list = latin(100)
        val phone = Phone(list.toMutableList(), at = 88)
        assertTrue(search(phone, list[5]) is NameSearch.Exact)
        val none = Phone(list.toMutableList(), at = 88)
        assertEquals(NameSearch.None, search(none, "Family"))
        assertTrue(trip!!.whole)
        val middle = Phone(list.toMutableList(), at = 50)
        search(middle, "Family")
        assertTrue(trip!!.told(), !trip!!.whole && "above was not searched" in trip!!.told())
        val straight = Phone(list.toMutableList(), jumps = true, at = 50)
        assertTrue("above the start", search(straight, list[5]) is NameSearch.Exact)
    }

    @Test fun theWayBackIsShort() {
        val list = latin(200).toMutableList().apply { set(4, "Family trip") }
        val phone = Phone(list.toMutableList(), jumps = true)
        assertEquals(NameSearch.Similar(listOf("Family trip"), 1), search(phone, "Family").also { assertTrue("Family trip" in phone.screen) })
        val before = Phone(list.toMutableList(), jumps = true).also { search(it, "Nobody") }.clock
        assertTrue("${phone.clock} $before", phone.clock - before <= JUMP + READ)
        val nobody = Phone(list.toMutableList(), jumps = true, at = 30)
        assertEquals(NameSearch.None, search(nobody, "Nobody"))
        assertEquals("nothing similar: as it was", 30, nobody.at)
        // Without jumps it goes back over a few screens only, and says where the name is.
        val paged = Phone(list.toMutableList())
        assertEquals(NameSearch.Similar(listOf("Family trip"), -1), search(paged, "Family"))
        assertTrue(trip!!.told(), "screens up" in trip!!.told())
        assertTrue(paged.clock < 8_900)
    }

    @Test fun similarNamesOfASortedListAreAllSeen() {
        val names = latin(400) + List(30) { "Ali " + word(it + 500) } + listOf("Omar Ali")
        val phone = Phone(names.sorted().toMutableList(), jumps = true)
        val found = search(phone, "Ali") as NameSearch.Similar
        assertEquals("they go over three screens", 30, found.titles.size)
        assertTrue("and nothing better can come", phone.clock < 2_000)
        val inside = Phone((latin(200) + "Omar Ali").sorted().toMutableList(), jumps = true)
        assertEquals(listOf("Omar Ali"), (search(inside, "Ali") as NameSearch.Similar).titles)
    }

    @Test fun theUserCanStopItAtAnyTime() {
        for (jumps in listOf(true, false)) {
            val phone = Phone(latin(1000).toMutableList(), jumps, gate = 1_000)
            assertThrows(ActionFailed::class.java) { search(phone, "Family") }
            assertTrue(phone.clock < 1_600)
        }
    }

    @Test fun aListThatDoesNotJumpAsItSaysIsPaged() {
        val list = latin(100)
        val phone = Phone(list.toMutableList(), jumps = true)
        val lame = object : NamePages by phone { override suspend fun goTo(position: Int) = false.also { phone.clock += 700 } }
        assertTrue(runBlocking { NameSearch.run(list[60], NameSearch.ALL, false, false, lame) } is NameSearch.Exact)
    }

    /** Contacts: 300 names, no jumps, 0.7 s for a page. [own]: where its search is seen. */
    private class WithSearch(val phone: Phone, val own: NamePages.OwnSearch, val page: Long = 250) : NamePages by phone {
        var asked = 0
        override suspend fun next() = phone.next().also { phone.clock += page }
        override suspend fun back() = phone.back().also { phone.clock += page }
        override suspend fun ownSearch() = (if (asked++ == 0) own else NamePages.OwnSearch.NONE)
    }
    private fun WithSearch.find(name: String, exact: Boolean = false, atOnce: Boolean = false): NameSearch.Found {
        phone.clock = 0
        return runBlocking { NameSearch.run(name, NameSearch.ALL, exact, atOnce, this@find) { trip = it } }
    }
    private fun contacts(names: List<String>, own: NamePages.OwnSearch = NamePages.OwnSearch.SHOWN, positions: Boolean = true) =
        WithSearch(Phone(names.toMutableList(), jumps = false, positions = positions), own)

    @Test fun aLongListWithItsOwnSearchIsLeftToThatSearch() {
        for (list in listOf(latin(300).sorted(), latin(300), arabic(300))) {
            val phone = contacts(list)
            assertEquals(NameSearch.None, phone.find(list[290]))
            assertEquals(NameSearch.Ended.OWN_SEARCH, trip!!.ended)
            assertEquals("23 of about 300 names, not searched further", trip!!.told())
            assertFalse("nobody may say that the name is missing", trip!!.whole || trip!!.sure)
            assertTrue("${phone.phone.clock}", phone.phone.pagings == 1 && phone.phone.clock < 1_000)
            // The model searches once more, so it goes on from here as before.
            assertEquals(NameSearch.None, phone.find(list[290]))
            assertEquals(NameSearch.Ended.TIME, trip!!.ended)
            assertTrue(phone.phone.at > 100)
        }
    }

    @Test fun aSearchThatScrolledAwayIsBackOnTheScreen() {
        val phone = contacts(latin(300), NamePages.OwnSearch.ABOVE)
        assertEquals(NameSearch.None, phone.find("Mmmfamily"))
        assertEquals(NameSearch.Ended.OWN_SEARCH, trip!!.ended)
        assertEquals(0, phone.phone.at)
    }

    @Test fun onlyAListThatIsTooLongIsLeft() {
        val long = latin(300)
        fun ended(phone: WithSearch, name: String = "Mmmfamily", atOnce: Boolean = false) = phone.find(name, exact = !atOnce, atOnce = atOnce).let { trip!!.ended }
        assertEquals("short enough", NameSearch.Ended.END, ended(contacts(latin(80))))
        assertEquals("no total", NameSearch.Ended.TIME, ended(contacts(long, positions = false)))
        assertEquals("no search of its own", NameSearch.Ended.TIME, ended(contacts(long, NamePages.OwnSearch.NONE)))
        assertEquals("the words describe a look", NameSearch.Ended.TIME, ended(contacts(long), atOnce = true))
        assertTrue("already on the second screen", contacts(long).find(long[20]) is NameSearch.Exact)
        val jumping = WithSearch(Phone(long.toMutableList(), jumps = true), NamePages.OwnSearch.SHOWN)
        assertTrue(jumping.find(long[290]) is NameSearch.Exact)
        assertEquals(0, jumping.asked)
    }

    @Test fun aSortedListGoesOnWhenTheNameIsClose() {
        for (list in listOf(latin(300).sorted(), sortedArabic(300))) {
            val last = list[22][0] // the last row of the second screen
            val near = list.indexOfFirst { it[0] > last }.let { next -> list.indexOfLast { it[0] == list[next][0] } }
            assertTrue(near > 22)
            assertTrue("${list[near]}", contacts(list).find(list[near]) is NameSearch.Exact)
            val far = contacts(list)
            assertEquals(NameSearch.None, far.find(list.last()))
            assertEquals(NameSearch.Ended.OWN_SEARCH, trip!!.ended)
        }
    }

    @Test fun aSimilarNameIsOfferedWithTheWordThatTheRestWasNotSearched() {
        val list = latin(300).toMutableList().apply { set(3, "Family trip") }
        val found = contacts(list).find("Family")
        assertEquals(listOf("Family trip"), (found as NameSearch.Similar).titles)
        assertEquals(NameSearch.Ended.OWN_SEARCH, trip!!.ended)
        assertTrue(trip!!.told().endsWith("not searched further"))
    }

    @Test fun thePagesOwnSearchIsNamed() {
        fun thing(name: String, field: Boolean = false, listed: Boolean = false, id: String = "", pressable: Boolean = true) = PageSearch.Thing(name, id, field, pressable, listed)
        for (yes in listOf(thing("Search contacts", field = true), thing("البحث في جهات الاتصال", field = true, listed = true), thing("Search"), thing("بحث"), thing("Search…", listed = true), thing("", id = "search action")))
            assertEquals(yes.name, 1, PageSearch.of(listOf(thing("Ali", listed = true), yes)))
        for (no in listOf(thing("Search party", listed = true), thing("Message", field = true), thing("Find my phone"), thing("Research"), thing("Search", pressable = false), thing("أبحاث")))
            assertEquals(no.name, -1, PageSearch.of(listOf(no)))
        assertEquals("the field first", 1, PageSearch.of(listOf(thing("Search"), thing("ابحث هنا", field = true))))
    }

    @Test fun howFarAndHowFast() {
        println("Simulated: list | name | six screens before | now by pages | now, unsorted with jumps | now, sorted with jumps")
        for (n in listOf(30, 200, 1000)) {
            val list = latin(n)
            for ((what, target) in listOf("last" to list.last(), "missing" to "Mmmfamily")) {
                fun cell(phone: Phone, most: Int = NameSearch.ALL): String {
                    val found = search(phone, target, most, exact = true)
                    return "${if (found is NameSearch.Exact) "found" else trip!!.ended.name.lowercase()} ${"%.1f".format(java.util.Locale.ROOT, phone.clock / 1000.0)} s"
                }
                println("Simulated: $n | $what | ${cell(Phone(list.toMutableList()), NameSearch.DOWN)} | ${cell(Phone(list.toMutableList()))} | " +
                    "${cell(Phone(list.toMutableList(), jumps = true))} | ${cell(Phone(list.sorted().toMutableList(), jumps = true))}")
            }
        }
    }
}
