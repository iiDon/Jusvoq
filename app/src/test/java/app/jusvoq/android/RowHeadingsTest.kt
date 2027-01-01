package app.jusvoq.android

import app.jusvoq.android.ScreenText.Called
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. "D · Diana Dixon" can be Diana below the letter D, or somebody called D. The rest of the list decides. */
class RowHeadingsTest {
    private fun headings(vararg rows: String) = RowHeadings().also { h -> rows.forEach { h.add(it) } }
    private fun RowHeadings.titles(row: String) = read(row).titles

    private val contacts = arrayOf("★ · Mum", "A · Adam Ant", "Ali", "Anna", "B · Bea", "Bob", "D · Diana Dixon", "Dora", "# · 050 000 0000")

    @Test fun twoGroupsShowThatTheListHasHeadings() {
        val list = headings(*contacts)
        for ((row, title) in listOf("★ · Mum" to "Mum", "D · Diana Dixon" to "Diana Dixon", "# · 050 000 0000" to "050 000 0000", "Ali" to "Ali"))
            assertEquals(row, listOf(title), list.titles(row))
        assertEquals("one saved as D, below her letter", "D · Dentist", list.read("D · D · Dentist").text)
        assertEquals("another letter is no heading of this name", listOf("X", "Mia"), list.titles("X · Mia"))
    }

    @Test fun arabicLettersTooInAnySpelling() {
        val list = headings("أ · أحمد", "إبراهيم", "آمنة", "ب · بدر", "ع · العنود", "عمر")
        for ((row, title) in listOf("أ · أحمد" to "أحمد", "ا · إبراهيم" to "إبراهيم", "أ · آمنة" to "آمنة", "ع · العنود" to "العنود"))
            assertEquals(row, listOf(title), list.titles(row))
    }

    @Test fun aSignThatIsReadAloudIsAHeadingToo() {
        val list = headings("H · Hana", "Ida", "M · Mum", "Ellipsis: … · أحمد علي", "إبراهيم", "ب · بدر سالم")
        assertEquals(listOf("أحمد علي"), list.titles("Ellipsis: … · أحمد علي"))
        assertEquals("a sentence is none", listOf("Song: one"), list.titles("Song: one · Mia"))
    }

    @Test fun aListSortedByTheLastNameHasThemToo() =
        assertEquals(listOf("Ali Dixon"), headings("A · Mia Adams", "Omar Aziz", "D · Ali Dixon", "Sara Dunn").titles("D · Ali Dixon"))

    @Test fun aSubtitleInEveryRowIsNoHeading() {
        val list = headings("A · Adam · Riyadh", "Ali · Jeddah", "B · Bea · Abha", "Bob · Dammam")
        assertEquals("Adam · Riyadh", list.read("A · Adam · Riyadh").text)
        assertEquals(listOf("Adam"), list.titles("A · Adam · Riyadh"))
    }

    @Test fun namesOfOneLetterStayInAChat() {
        val chats = headings("X · last message", "A · online", "Ali · hello", "Sara · see you", "★ · hi")
        for ((row, title) in listOf("X · last message" to "X", "A · online" to "A", "★ · hi" to "★", "Ali · hello" to "Ali")) assertEquals(row, listOf(title), chats.titles(row))
        assertEquals("nothing else is known", listOf("X"), headings("X · last message").titles("X · last message"))
        assertEquals(listOf("X"), chats.titles("X"))
        assertEquals("the message only looks like a name", listOf("A", "Are you there?"), chats.titles("A · Are you there?"))
    }

    @Test fun oneGroupAloneLeavesBothNames() {
        assertEquals(listOf("D", "Diana Dixon"), headings("Dan", "D · Diana Dixon", "Dora").titles("D · Diana Dixon"))
        assertEquals(listOf("★", "Mum"), headings("★ · Mum", "Ali", "Anna").titles("★ · Mum"))
    }

    @Test fun aWordIsAHeadingOnlyWhereTheListSaysSo() {
        val list = RowHeadings().apply { add("Favourites", plain = true); add("Favourites · Mum"); add("Ali"); add("Anna") }
        assertEquals(listOf("Favourites", "Mum"), list.titles("Favourites · Mum"))
        val settings = RowHeadings().apply { add("Bluetooth", plain = true); add("Bluetooth · On"); add("Wi-Fi · Home"); add("Battery · 80%") }
        assertEquals(listOf("Bluetooth"), settings.titles("Bluetooth · On"))
        assertEquals(listOf("Wi-Fi"), headings("Wi-Fi · Connected", "Display", "Sound").titles("Wi-Fi · Connected"))
    }

    // ---- a press ----

    private fun row(label: String, vararg titles: String) = Called(label, "", false, usable = true, listed = true, titles = titles.toList())

    @Test fun aNamePressesOnlyARowWithoutDoubt() {
        val sure = listOf(row("D · Diana Dixon", "Diana Dixon"), row("Dora", "Dora"))
        assertEquals(0, ScreenText.meant("Diana Dixon", sure))
        assertEquals("the heading is no name", -1, ScreenText.meant("D", sure))
        val both = listOf(row("D · Diana Dixon", "D", "Diana Dixon"), row("Dora", "Dora"))
        for (name in listOf("D", "Diana Dixon")) for (late in listOf(false, true)) assertEquals(name, -1, ScreenText.meant(name, both, late))
        assertEquals("but it is offered", listOf(0), ScreenText.similar("Diana Dixon", both))
        assertEquals("the whole line has one meaning", 0, ScreenText.meant("D · Diana Dixon", both))
        assertNull("two rows could be her", ScreenText.meant("Diana Dixon", both + row("Diana Dixon", "Diana Dixon")))
    }

    // ---- a search ----

    /** Contacts, 12 on a screen. The first of each letter has it in its own row. */
    private class Phone(names: List<String>, val jumps: Boolean, val numbered: Boolean = jumps, val headed: Boolean = true) : NamePages {
        val items = names.mapIndexed { i, name -> if (headed && (i == 0 || names[i - 1][0] != name[0])) "${name[0]} · $name" else name }
        var at = 0
        var clock = 0L
        private val end = maxOf(0, items.size - 12)
        val screen get() = items.drop(at).take(12)
        override fun now() = clock
        override suspend fun names(): List<String> { clock += 10; return listOf("Contacts") + screen }
        override fun list() = NameList(screen.mapIndexed { i, label -> NameRow(Titles.of(label), (at + i).takeIf { numbered }, label) }, if (numbered) items.size else 0, jumps, up = at > 0)
        override suspend fun next() = (at < end).also { if (it) { clock += 200; at = minOf(at + 11, end) } }
        override suspend fun back() = (at > 0).also { if (it) { clock += 200; at = maxOf(at - 11, 0) } }
        override suspend fun goTo(position: Int): Boolean { clock += 100; at = minOf(position, end); return true }
    }

    private var trip: NameSearch.Trip? = null
    private fun find(phone: Phone, name: String, exact: Boolean = false) = runBlocking { NameSearch.run(name, NameSearch.ALL, exact, false, phone) { trip = it } }

    private val latin = ('A'..'Z').flatMap { a -> listOf("ana", "emo", "ila", "oro", "uma", "yna").map { "$a$it" } }
    private val arabic = "ابتجحخدرزسشصطعغفقكلمنهوي".flatMap { a -> listOf("ابر", "تسن", "دلع", "سمر", "نور").map { "$a$it" } }

    @Test fun theFirstNameOfEveryLetterIsFound() {
        for (names in listOf(latin, arabic)) for (jumps in listOf(true, false)) for (headed in listOf(true, false)) for (i in names.indices) {
            val phone = Phone(names, jumps, headed = headed)
            val found = find(phone, names[i])
            assertTrue("${names[i]} $jumps $headed: $found", found is NameSearch.Exact && phone.screen[found.index - 1].endsWith(names[i]))
        }
    }

    @Test fun aSortedListWithHeadingsStillProvesThatANameIsMissing() {
        for ((names, name) in listOf(latin to "Mbbb", arabic to "متتت")) for (jumps in listOf(true, false)) {
            assertEquals(NameSearch.None, find(Phone(names, jumps), name, exact = true))
            assertEquals("$name $jumps", NameSearch.Ended.SORTED, trip!!.ended)
        }
    }

    @Test fun aRowInDoubtWhereTheNameWouldBeProvesNothing() {
        // Only one row looks like a heading, and it stands exactly there.
        val names = latin.filter { it[0] in "MN" } + List(20) { "O${'a' + it}" } + List(20) { "P${'a' + it}" }
        val order = NameOrder("Nzz")
        order.add(names.mapIndexed { i, name -> NameRow(name, i) })
        assertTrue(order.place()!!.run { proven && clear })
        order.add(listOf(NameRow("O", 12, "O · Oa", sure = false)))
        assertTrue(order.place()!!.run { proven && !clear && before == 11 && after == 13 })
        order.add(listOf(NameRow("Oa", 12, "O · Oa")))
        assertTrue("known by now", order.place()!!.clear)
    }

    @Test fun aSimilarNameBelowAHeadingIsOfferedByItsOwnName() {
        val found = find(Phone(latin.map { if (it == "Dana") "Dana Dixon" else it }, jumps = false), "Dana")
        assertEquals(listOf("Dana Dixon"), (found as NameSearch.Similar).titles)
        assertTrue(found.index > 0)
    }

    // ---- the same row later ----

    @Test fun aRebuiltRowBelowTheSameLetterIsSomebodyElse() {
        fun look(title: String) = RebuiltRow.Look(title, null, false, true, 1, listOf(title))
        assertNull(RebuiltRow.same("D Diana Dixon", listOf("D Dan", "Dora"), ::look))
        assertEquals("D Diana Dixon", RebuiltRow.same("D Diana Dixon", listOf("D Diana Dixon", "Dora"), ::look))
    }
}
