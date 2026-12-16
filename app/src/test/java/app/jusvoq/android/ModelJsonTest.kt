package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class ModelJsonTest {
    @Test fun ambiguousAnswersNeverClearAVerification() {
        val no = """{"yes":false,"why":"not visible"}"""
        assertEquals("no", verificationAnswer(no).getString("answer"))
        assertEquals("not visible", verificationAnswer(no).getString("why"))
        assertEquals("yes", verificationAnswer("""{"yes":true}""").getString("answer"))
        for (raw in listOf(no + """{"yes":true}""", no + "\u0000", """{"yes":"false"}""", "{}")) {
            assertThrows(ActionFailed::class.java) { verificationAnswer(raw) }
        }
    }

    @Test fun visualSelectionRequiresOneIntegerWithoutCoercion() {
        for (id in listOf(0, 2, 2147483647)) assertEquals(id, visualTargetId("""{"id":$id}"""))
        for (id in listOf("2.8", "\"2\"", "4294967298", "-1", "false", "null")) {
            assertThrows(ActionFailed::class.java) { visualTargetId("""{"id":$id}""") }
        }
        assertThrows(ActionFailed::class.java) { visualTargetId("""{"id":1}{"id":2}""") }
    }

    @Test fun malformedTranscriptsStaySilent() {
        val text = """{"text":"  افتح الإعدادات  "}"""
        assertEquals("افتح الإعدادات", transcriptText(text))
        for (raw in listOf(text + "{}", text + "\u0000", """{"text":false}""", """{"text":{}}""", "")) {
            assertEquals("", transcriptText(raw))
        }
    }
}
