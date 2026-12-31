package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExactLabelTest {
    @Test fun fullLabelsOnly() {
        val labels = listOf("Language preferences", "System Language", " Language ")
        assertEquals(2, Rules.exactLabel("language", labels))
        assertEquals(-1, Rules.exactLabel("Language", labels.take(2)))
        assertEquals(-1, Rules.exactLabel("Language", listOf("Language · English")))
        assertEquals(-1, Rules.exactLabel("ـ", listOf("")))
    }

    @Test fun ambiguousRowsStayAmbiguous() {
        assertNull(Rules.exactLabel("Wi-Fi", listOf("Wi-Fi", "Wi-Fi ")))
        assertNull(Rules.exactLabel("إعدادات", listOf("اعدادات", "إعدادات")))
        assertEquals(1, Rules.exactLabel("إعْدادات اللغة", listOf("اللغة", "اعدادات  اللغة")))
    }

    @Test fun theTitleOfARowIsEnoughButNothingSimilarIs() {
        for ((small, big) in listOf("العائلة" to "العائلة الكبيرة", "Mom" to "Mom Work")) {
            assertEquals(1, Rules.exactRow(small, listOf("$big · hi", "$small · hi")))
            assertEquals(-1, Rules.exactRow(small, listOf("$big · hi", "Ali · $small", small + "x")))
            assertNull(Rules.exactRow(small, listOf("$small · one", "$small · two")))
            assertEquals("The whole row comes first", 1, Rules.exactRow("$small · two", listOf("$small · one", "$small · two")))
        }
    }
}
