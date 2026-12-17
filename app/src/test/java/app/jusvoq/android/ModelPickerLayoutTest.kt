package app.jusvoq.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model picker must handle large text and short screens like the other pickers and dialogs. */
class ModelPickerLayoutTest {
    private val source = File("src/main/java/app/jusvoq/android/PreferencesScreen.kt").readText().replace("\r\n", "\n")

    /** The text of the top-level function [name], up to the next top-level declaration. */
    private fun body(name: String): String {
        val start = source.indexOf("fun $name(")
        assertTrue("$name not found", start >= 0)
        val end = Regex("\n(@Composable|private fun|internal fun|private val|/\\*\\*)").find(source, start + 1)?.range?.first ?: source.length
        return source.substring(start, end)
    }

    @Test
    fun modelRowMovesItsChangeLabelUnderTheTextWhenCrowded() {
        // The model row has no logo. 320 dp phone at 200% text, then roomy cases.
        assertTrue(pickerCrowded(320f - 40 - 36, avatar = false, fontScale = 2f))
        assertFalse(pickerCrowded(320f - 40 - 36, avatar = false, fontScale = 1f))
        assertFalse(pickerCrowded(411f - 40 - 36, avatar = false, fontScale = 1.3f))
        assertFalse(pickerCrowded(560f - 36, avatar = false, fontScale = 2f))
    }

    @Test
    fun modelRowUsesTheSharedCrowdedRowAndNotItsOwnLayout() {
        assertTrue(body("PickerRow").contains("pickerCrowded("))
        assertTrue(body("ModelPicker").contains("PickerRow {"))
        assertTrue(source.contains("PickerRow(avatar = {")) // the provider row
    }

    @Test
    fun modelDialogScrollsLikeEveryOtherChoiceDialog() {
        assertTrue(body("ModelPicker").contains("ChoiceDialog(title"))
        val dialog = body("ChoiceDialog")
        assertTrue(dialog.contains("verticalScroll(rememberScrollState())"))
        assertTrue(dialog.contains("weight(1f, fill = false)")) // the buttons stay visible below the list
        assertTrue(dialog.contains("readingOrder"))
    }
}
