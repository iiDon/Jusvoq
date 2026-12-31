package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

/** Refs #75. A page can build its rows anew between the last look and the press. Nothing was sent then, so one more look is allowed. */
class RebuiltRowTest {
    private fun row(title: String = "Wi\u2011Fi", on: Boolean? = true, control: Boolean = true, clickable: Boolean = true, window: Int = 1, names: List<String> = listOf(title)) =
        RebuiltRow.Look(title, on, control, clickable, window, names)

    private fun again(old: RebuiltRow.Look, vararg now: RebuiltRow.Look, texts: String = "") = RebuiltRow.pressable(old, now.toList(), texts) { it }

    @Test fun theSameRowIsFoundOnTheRebuiltPage() {
        assertEquals(row(), again(row(), row("Mobile data"), row(), row("Settings", null)))
        assertEquals("only its summary has loaded", "Wi\u2011Fi \u00b7 Home", again(row(), row("Wi\u2011Fi \u00b7 Home"))?.title)
        assertNotNull("a row and the switch in it are not two of the same", again(row(), row(), row(on = null, control = false)))
    }

    @Test fun aRowThatIsGoneOrThereTwiceIsNot() {
        assertNull(again(row()))
        assertNull(again(row(), row("Wi\u2011Fi calling")))
        assertNull(again(row(), row(), row()))
        assertNull("without a name nothing can be compared", again(row(""), row("")))
    }

    @Test fun anotherStateKindOrWindowIsAnotherRow() {
        assertNull("the user was faster", again(row(), row(on = false)))
        assertNull(again(row(), row(on = null)))
        assertNull(again(row(), row(control = false)))
        assertNull(again(row(), row(clickable = false)))
        assertNull(again(row(), row(window = 2)))
    }

    @Test fun aRowThatIsSensitiveNowIsNotPressed() {
        assertNull(again(row("Reset", null), row("Reset", null, names = listOf("Reset", "Delete all data"))))
        assertNull(again(row("Next", null), row("Next", null, names = listOf("Next", "Send"))))
        assertNotNull(again(row("Next", null), row("Next", null, names = listOf("Next", "Page 2"))))
        val off = row("Allow notifications")
        assertNull("only the caller knows that it is switched off", again(off, off))
        assertNotNull(again(off.copy(names = Ways.withoutAllow(off.names)), off.copy(names = Ways.withoutAllow(off.names))))
    }

    @Test fun onlyARebuiltRowGetsOneMoreLookAndNeverAfterAConfirmation() {
        assertTrue(PressCheck.REBUILT.mayLookAgain(confirmed = false, named = true, again = false))
        assertFalse("once only", PressCheck.REBUILT.mayLookAgain(confirmed = false, named = true, again = true))
        assertFalse("the user saw the old row", PressCheck.REBUILT.mayLookAgain(confirmed = true, named = true, again = false))
        assertFalse("a place or a number has no name to compare", PressCheck.REBUILT.mayLookAgain(confirmed = false, named = false, again = false))
        for (other in PressCheck.entries - PressCheck.REBUILT) assertFalse(other.name, other.mayLookAgain(confirmed = false, named = true, again = false))
    }
}
