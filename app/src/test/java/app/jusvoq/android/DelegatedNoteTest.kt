package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Issue #10. Agent hands the string from [delegatedNote] to the live model. The planner itself needs the phone,
 * so these tests drive the same two functions Brain.plan and Agent.delegate are built from.
 */
class DelegatedNoteTest {
    private val steps = listOf("old step", "فتح الإعدادات", "typed \"مرحبا hello\"", "scrolled down", "clicked #3")

    private fun failingPlanner(error: ActionFailed): suspend () -> String = {
        withDoneReport<String> { done ->
            done += steps
            throw error
        }
    }

    @Test fun aQuotaFailureAfterCompletedStepsReachesTheLiveModelWithThem() = runBlocking {
        for (status in listOf(429, 503)) {
            val states = mutableListOf<String>()
            val note = delegatedNote(7, states::add, plan = failingPlanner(ActionFailed("model fallback answered HTTP $status")))
            assertTrue(note.startsWith("[note] Delegated task #7 ended (failed): model fallback answered HTTP $status."))
            assertTrue("do not repeat" in note)
            // The last four confirmed steps survive the 400-character cut, in Arabic and English.
            for (step in steps.drop(1)) assertTrue(step, step in note)
            assertFalse("old step" in note)
            assertEquals(listOf("failed"), states)
        }
    }

    @Test fun longStepsStillFitTheNoteTheLiveModelReads() = runBlocking {
        val long = List(8) { "ن".repeat(200) }
        val note = delegatedNote(1, {}) {
            withDoneReport<String> { done ->
                done += long
                throw ActionFailed("model fallback answered HTTP 429")
            }
        }
        assertTrue("do not repeat" in note)
        // The cut keeps the start of each step, so the model still learns that four steps ran.
        assertEquals(4, note.split("ن".repeat(50)).size - 1)
        assertTrue(note.length <= "[note] Delegated task #1 ended (failed): ".length + 400)
    }

    @Test fun aFailureBeforeAnyStepAddsNoClaimAboutWhatRan() = runBlocking {
        val note = delegatedNote(2, {}) { withDoneReport<String> { throw ActionFailed("model fallback answered HTTP 503") } }
        assertEquals("[note] Delegated task #2 ended (failed): model fallback answered HTTP 503", note)
    }

    @Test fun aFinishedTaskReportsItsSummary() = runBlocking {
        val states = mutableListOf<String>()
        val note = delegatedNote(3, states::add) { withDoneReport { done -> done += "scrolled down"; "تم فتح الإعدادات" } }
        assertEquals("[note] Delegated task #3 ended (done): تم فتح الإعدادات", note)
        assertEquals(listOf("done"), states)
    }

    @Test fun aStoppedTaskSendsNoNote() {
        val states = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                delegatedNote(4, states::add) {
                    withDoneReport<String> { done -> done += "scrolled down"; throw CancellationException("stopped") }
                }
            }
        }
        assertEquals(listOf("stopped"), states)
    }
}
