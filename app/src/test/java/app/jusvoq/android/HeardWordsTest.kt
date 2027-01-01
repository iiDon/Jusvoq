package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** The results of Google's speech service from November 2026, and of services that send plain words. */
class HeardWordsTest {
    @Test fun theNewestWordsBelongToTheWordsSoFar() {
        val said = HeardWords()
        assertEquals("open settings", said.partial("", "open settings", false))
        assertEquals("open settings", said.partial("open", " settings", false))
        assertEquals("open settings", said.partial("open settings", "", false))
        assertEquals("\u0627\u0641\u062A\u062D \u0627\u0644\u0625\u0639\u062F\u0627\u062F\u0627\u062A",
            said.partial("\u0627\u0641\u062A\u062D", "\u0627\u0644\u0625\u0639\u062F\u0627\u062F\u0627\u062A", false))
    }

    @Test fun aMarkedSentenceIsUsedWhenTheResultIsEmpty() {
        val said = HeardWords()
        said.partial("open", " settings", false)
        said.partial("open settings", null, true)
        assertEquals("open settings", said.result(null))
        assertEquals("open settings", said.result(""))
        assertEquals("open settings now", said.result("open settings now"))
    }

    @Test fun wordsThatWereNotMarkedAreNeverActedOn() {
        val said = HeardWords()
        said.partial("open settings", null, false)
        assertNull(said.result(null))
        said.partial(null, null, true)
        assertNull(said.result(null))
    }

    /** Seen from that service in January 2027: the other readings come with the marked words, and the final result is empty. */
    @Test fun theOtherReadingsComeWithTheMarkedSentence() {
        val said = HeardWords()
        said.partial("open setting", null, false, listOf("open setting"))
        assertEquals(emptyList<String>(), said.readings)
        said.partial("open setting", null, true, listOf("open setting", "open settings"), floatArrayOf(.9f, .8f))
        assertEquals(listOf("open setting", "open settings"), said.readings)
        assertEquals(2, said.scores!!.size)
        assertEquals("open settings", said.result("open settings"))
        said.partial("now", null, true, listOf("now", "no"), floatArrayOf(.9f, .8f))
        assertEquals("they only cover the last part", emptyList<String>(), said.readings)
        assertNull(said.scores)
        assertEquals("open setting now", said.result(null))
    }

    @Test fun plainServicesStayAsTheyWere() {
        val said = HeardWords()
        assertEquals("open settings", said.partial("open settings", null, false))
        assertNull(said.partial(null, null, false))
        assertEquals("open settings", said.result("open settings"))
    }
}
