package app.jusvoq.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. The exact title is looked for on every page before a similar one is offered. Nothing here can press. */
class NameSearchTest {
    /** [held]: names further down that the page already holds. */
    private class Pages(vararg val all: List<String>, val held: List<String> = emptyList(), val target: String = "", override val sideways: Boolean = false) : NamePages {
        var at = 0
        var looks = 0
        var downs = 0
        var ups = 0
        var others = 0
        var sees = -1
        override suspend fun names() = all[at].also { looks++ }
        override suspend fun jump() = (target in held).also { if (it) at = all.indexOfFirst { page -> target in page } }
        override suspend fun other(page: Int) = sees.also { others++ }
        override suspend fun next() = (at < all.lastIndex).also { if (it) { at++; downs++ } }
        override suspend fun back() = (at > 0).also { if (it) { at--; ups++ } }
    }

    private fun run(pages: Pages, target: String, most: Int = NameSearch.DOWN, exact: Boolean = false, atOnce: Boolean = false) =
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
        assertEquals(NameSearch.None, run(long, "Family"))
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
}
