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
}
