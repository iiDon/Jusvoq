package app.jusvoq.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Caption scrolling (#72): a reader who scrolls back keeps their place while the call adds lines,
 * and returns to the live captions by reaching the end or pressing "Jump to latest".
 * The test feeds real [Call.transcript] updates (with its rolling 60-line window) in English and Arabic.
 */
class CaptionReaderTest {
    private val english = { n: Int -> if (n % 2 == 0) "Caption $n: which setting should I open?" else "Caption $n: open Wi-Fi settings." }
    private val arabic = { n: Int -> if (n % 2 == 0) "السطر $n: أي إعداد أفتح؟" else "السطر $n: افتح إعدادات gemini-live-2.5 الآن." }

    @Before fun fresh() = Call.update { CallState() }
    @After fun reset() = Call.update { CallState() }

    private fun live() = Call.state.value.lines

    /** One closed line per update, alternating sides as in a real call. */
    private fun say(n: Int, text: (Int) -> String) {
        Call.transcript(fromUser = n % 2 == 0, piece = text(n))
        Call.endLine()
    }

    private fun fill(count: Int, text: (Int) -> String) = repeat(count) { say(it, text) }

    private fun keepsPlaceAcrossThirtyUpdates(text: (Int) -> String) {
        fill(40, text)
        // The reader drags back toward older captions: freeze what is on screen.
        val seen = live()
        var reading = readerSnapshot<Line>(null, live(), moving = true, backward = true, canScrollForward = true)
        assertSame(seen, reading)
        for (n in 40 until 70) {
            say(n, text)
            // The list keeps moving under the reader's finger or rests mid-way: neither changes the snapshot.
            reading = readerSnapshot(reading, live(), moving = n % 2 == 0, backward = n % 3 != 0, canScrollForward = true)
            assertSame("update $n moved the reader", seen, reading)
        }
        // The call's rolling window dropped the oldest lines, but the reader still sees them.
        assertEquals(60, live().size)
        assertEquals(text(0), seen.first().text)
        assertTrue(text(0) !in live().map { it.text })
        assertEquals(text(69), live().last().text)
        assertEquals(text(39), reading!!.last().text)
    }

    @Test fun englishReaderKeepsPlaceAcrossThirtyUpdates() = keepsPlaceAcrossThirtyUpdates(english)

    @Test fun arabicReaderKeepsPlaceAcrossThirtyUpdates() = keepsPlaceAcrossThirtyUpdates(arabic)

    private fun returnsToLiveCaptions(text: (Int) -> String) {
        fill(40, text)
        var reading = readerSnapshot<Line>(null, live(), moving = true, backward = true, canScrollForward = true)
        for (n in 40 until 70) say(n, text)
        // Dragging forward to the end shows the live captions again.
        assertSame(reading, readerSnapshot(reading, live(), moving = true, backward = false, canScrollForward = true))
        reading = readerSnapshot(reading, live(), moving = false, backward = false, canScrollForward = false)
        assertNull(reading)
        assertEquals(text(69), (reading ?: live()).last().text)

        // "Jump to latest" is the same release: the button sets the snapshot to null.
        reading = readerSnapshot(null, live(), moving = true, backward = true, canScrollForward = true)
        say(70, text)
        assertEquals(text(69), reading!!.last().text)
        reading = null
        assertEquals(text(70), (reading ?: live()).last().text)

        // Following again: the next backward drag freezes the new latest lines.
        say(71, text)
        reading = readerSnapshot(reading, live(), moving = true, backward = true, canScrollForward = true)
        assertEquals(text(71), reading!!.last().text)
    }

    @Test fun englishReaderReturnsToLiveCaptions() = returnsToLiveCaptions(english)

    @Test fun arabicReaderReturnsToLiveCaptions() = returnsToLiveCaptions(arabic)

    @Test fun onlyABackwardDragFreezesTheCaptions() {
        fill(10, english)
        val now = live()
        // Idle, a forward drag, or a short list that cannot scroll all keep following the call.
        assertNull(readerSnapshot<Line>(null, now, moving = false, backward = true, canScrollForward = true))
        assertNull(readerSnapshot<Line>(null, now, moving = true, backward = false, canScrollForward = true))
        assertNull(readerSnapshot<Line>(null, now, moving = true, backward = true, canScrollForward = false))
    }

    @Test fun aFrozenSnapshotIsNotReplacedByANewerBackwardDrag() {
        fill(10, english)
        val frozen = readerSnapshot<Line>(null, live(), moving = true, backward = true, canScrollForward = true)
        fill(5, arabic)
        assertSame(frozen, readerSnapshot(frozen, live(), moving = true, backward = true, canScrollForward = true))
    }
}
