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

    @Test fun plainServicesStayAsTheyWere() {
        val said = HeardWords()
        assertEquals("open settings", said.partial("open settings", null, false))
        assertNull(said.partial(null, null, false))
        assertEquals("open settings", said.result("open settings"))
    }
}
