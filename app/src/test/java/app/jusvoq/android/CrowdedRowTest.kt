package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Widths are the space each row gets inside the 20 dp screen margins (and 18 dp card padding). */
class CrowdedRowTest {
    private fun picker(screen: Float, font: Float, avatar: Boolean = true) =
        crowded(screen - 40 - 36, if (avatar) 94f else 40f, 130f, font)

    private fun step(screen: Float, font: Float) = crowded(screen - 40, 92f, 155f, font)
    private fun header(screen: Float, font: Float) = crowded(screen - 40, 110f, 130f, font)

    @Test
    fun compactWidthAtDoubleFontStacksEveryRow() {
        // API 37 at 320 dp and 200%: "Gemini" was 54 dp wide over several lines.
        assertTrue(picker(320f, 2f))
        assertTrue(picker(320f, 2f, avatar = false))
        assertTrue(step(320f, 2f))
        assertTrue(header(320f, 2f))
    }

    @Test
    fun commonPhonesKeepOneRowAtDefaultAndModerateFonts() {
        for (screen in listOf(320f, 411f)) {
            assertFalse(picker(screen, 1f))
            assertFalse(step(screen, 1f))
            assertFalse(header(screen, 1f))
        }
        assertFalse(picker(411f, 1.3f))
        assertFalse(step(411f, 1.3f))
        assertFalse(header(411f, 1.3f))
    }

    @Test
    fun landscapeAtDoubleFontKeepsTheCallHeaderOnOneRow() {
        // 714 dp landscape is capped at 560 dp of content.
        assertFalse(header(600f, 2f))
        assertFalse(step(600f, 2f))
    }

    @Test
    fun wordmarkRendersAtItsLogoSizeAtEveryFontScale() {
        for (scale in listOf(0.85f, 1f, 1.3f, 2f)) {
            org.junit.Assert.assertEquals(25f, unscaledSp(25f, scale) * scale, 0.001f)
        }
    }
}
