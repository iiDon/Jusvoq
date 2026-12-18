package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Test

/** A picker row keeps its spoken label even when Compose drops the text of a half-scrolled row. */
class PickerDescriptionTest {
    @Test
    fun nameThenValue() {
        assertEquals("Planner model, \u2066gemini-3.5\u2069", pickerDescription("Planner model", "\u2066gemini-3.5\u2069"))
        assertEquals("Gemini, Google · Live audio", pickerDescription("Gemini", "Google · Live audio"))
    }

    @Test
    fun blankPartsAreLeftOut() {
        assertEquals("Fast model", pickerDescription("Fast model", ""))
        assertEquals("Fast model", pickerDescription("Fast model", "  "))
        assertEquals("", pickerDescription("", ""))
    }
}
