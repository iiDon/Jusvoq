package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/**
 * Text sits beside icons everywhere, and Compose centres the line box, not the letters. So in both fonts the middle of
 * the line (ascent to descent) must be the middle of the capitals, or the text looks too high or too low.
 */
class FontCentreTest {
    private class Font(name: String) {
        private val data = ByteBuffer.wrap(File("src/main/res/font/$name.ttf").readBytes())
        private fun table(tag: String): Int = (0 until data.getShort(4)).map { 12 + 16 * it }
            .first { at -> String(ByteArray(4) { data.get(at + it) }) == tag }.let { data.getInt(it + 8) }

        private val em = data.getShort(table("head") + 18).toFloat()
        private val os2 = table("OS/2")
        val lines = listOf(table("hhea") + 4, os2 + 68).map { data.getShort(it) / em to data.getShort(it + 2) / em }
        val capitals = data.getShort(os2 + 88) / em
    }

    @Test fun theLineIsCentredOnTheLetters() {
        for (name in listOf("jusvoq_latin", "jusvoq_arabic")) {
            val font = Font(name)
            for ((ascent, descent) in font.lines) assertEquals(name, font.capitals / 2, (ascent + descent) / 2, .01f)
        }
    }
}
