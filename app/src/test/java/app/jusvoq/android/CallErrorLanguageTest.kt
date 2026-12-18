package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

// A call error shown after the user switches language must be in the new language (#12):
// the state keeps both texts and the screen picks one when it draws.
class CallErrorLanguageTest {
    @Test
    fun errorKeepsBothLanguages() {
        val state = CallState(error = Said("Check your Gemini key and its permissions", "مفتاح Gemini غير صحيح أو ما له صلاحية"))
        assertTrue(state.error.isNotBlank())
        assertEquals("Check your Gemini key and its permissions", state.error.en)
        assertTrue(state.error.ar.any { it in '\u0600'..'\u06ff' })
    }

    @Test
    fun noErrorByDefault() {
        assertFalse(CallState().error.isNotBlank())
        assertFalse(Said.NONE.isNotBlank())
    }
}
