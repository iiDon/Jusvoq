package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ActionBatchTest {
    @Test fun onlySuccessfulNavigationRequestsATransitionCheck() = runBlocking {
        for ((lines, expected) in listOf(
            listOf("press back") to true,
            listOf("click #3") to true,
            listOf("settings wifi") to true,
            listOf("open \"Settings\"") to true,
            listOf("click #3", "invalid") to false,
            listOf("click #3", "scroll down") to false,
            listOf("press back", "press back") to true,
            listOf("press back", "press home") to false,
            listOf("press back", "invalid") to false,
            listOf("press back", "press enter") to false,
        )) {
            val result = actionBatch(lines, { afterNavigation -> afterNavigation.toString() }) {
                if (it.text == "enter") throw ActionFailed("refused")
                "done"
            }
            assertEquals(expected.toString(), result.getString("screen"))
        }
    }

    @Test fun shortcutReturnsReceiptWithoutReadingAnotherScreen() = runBlocking {
        val result = actionBatch(listOf("scroll down"), screen = null) {
            assertEquals("scroll", it.verb)
            ScrollReceipt.confirmed("down")
        }
        assertTrue(result.getBoolean("ok"))
        assertEquals("scrolled down", result.getJSONArray("done").getString(0))
        assertFalse(result.has("screen"))
    }

    @Test fun modelGetsOneFreshScreenEvenAfterARefusal() = runBlocking {
        val events = mutableListOf<String>()
        val result = actionBatch(listOf("press home", "settings language", "scroll down"), {
            events += "screen"
            "current"
        }) {
            events += it.verb
            if (it.verb == "settings") throw ActionFailed("unavailable")
            "ok"
        }
        assertEquals(listOf("press", "settings", "screen"), events)
        assertFalse(result.getBoolean("ok"))
        assertEquals("settings language: unavailable", result.getString("error"))
        assertEquals("current", result.getString("screen"))
        assertEquals(1, result.getJSONArray("done").length())
    }

    @Test fun cancellationDoesNotTriggerAReadOrReplay() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                actionBatch(listOf("press home", "press home"), { error("unexpected read") }) {
                    calls++
                    throw CancellationException("stop")
                }
            }
        }
        assertEquals(1, calls)
    }

    @Test fun queuedShortcutsExpireOnCorrectionWindowSwitchOrGuideMode() {
        var window = ScrollWindow("fixture", 1, Any())
        val context = ScrollContext({ 42L }) { window }
        val first = requireNotNull(context.begin("open settings", false, false))
        assertTrue(context.valid(first, false))
        assertFalse(context.valid(first, true))
        context.begin("actually wait", false, true)
        assertFalse(context.valid(first, false))
        val scroll = requireNotNull(context.begin("scroll down", false, false))
        window = window.copy(epoch = Any())
        assertFalse(context.valid(scroll, false))
        context.clear()
        assertFalse(context.valid(scroll, false))
    }
}
