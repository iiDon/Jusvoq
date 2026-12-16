package app.jusvoq.android

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class ChatInputGuardTest {
    @Test fun correctionWhileQueuedRejectsBeforeInputAndReleasesLock() = runBlocking {
        val hands = Mutex(locked = true)
        var changed = false
        var refused = false
        val job = launch(ChatInputGuard { changed }, start = CoroutineStart.UNDISPATCHED) {
            try {
                hands.withCurrentInput { fail("Superseded action ran") }
            } catch (_: ActionFailed) {
                refused = true
            }
        }
        assertTrue(job.isActive)
        changed = true
        hands.unlock()
        job.join()
        assertTrue(refused)
        assertEquals("fresh", hands.withCurrentInput { "fresh" })
    }

    @Test fun correctionBetweenCommandsKeepsOnlyTheFirstReceipt() = runBlocking {
        val hands = Mutex()
        var changed = false
        val executed = mutableListOf<String>()
        val result = withContext(ChatInputGuard { changed }) {
            actionBatch(listOf("settings display", "press home"), screen = null) { command ->
                hands.withCurrentInput {
                    executed += command.verb
                    changed = true
                    "requested"
                }
            }
        }
        assertFalse(result.getBoolean("ok"))
        assertEquals(listOf("settings"), executed)
        assertEquals(1, result.getJSONArray("done").length())
        assertTrue(result.getString("error").contains("Request changed"))
    }

    @Test fun cancellationDoesNotBecomeARefusal() = runBlocking {
        val hands = Mutex(locked = true)
        val job = launch(ChatInputGuard { false }, start = CoroutineStart.UNDISPATCHED) {
            hands.withCurrentInput { fail("Cancelled command ran") }
        }
        job.cancelAndJoin()
        hands.unlock()
        assertTrue(job.isCancelled)
        withContext(ChatInputGuard { false }) {
            assertEquals(42, hands.withCurrentInput { 42 })
        }
    }
}
