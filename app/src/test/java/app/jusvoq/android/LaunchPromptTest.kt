package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchPromptTest {
    @Test fun readyContentStopsIdlePollingButLeavesTimeForControllerVerification() {
        val window = LaunchWindow(5000L, firstContent = 5000L)
        for (settled in 250L..700L) {
            var now = 5000L + settled
            while (now < 5650L) {
                val wait = window.pollDelay(now)
                assertTrue(wait in 1L..75L)
                now += wait
            }
            assertTrue(now in 5650L..5700L)
            assertTrue(window.open(now))
        }
        assertEquals(1L, window.pollDelay(5699L))
        assertEquals(0L, window.pollDelay(5700L))
        assertEquals(0L, window.pollDelay(5800L))
        assertTrue(window.open(6199L))
        assertFalse(window.open(6200L))
    }

    @Test fun screenReadOverlapsPollingButDoesNotShortenControllerVerification() {
        val window = LaunchWindow(5200L, firstContent = 5000L)
        assertEquals(50L, window.pollDelay(5650L))
        assertEquals(0L, window.pollDelay(5700L))
        assertTrue(window.open(6399L))
        assertFalse(window.open(6400L))
    }

    @Test fun settlementConsumesTheObservationBudget() {
        val window = LaunchWindow(5000L)
        fun waitAfter(settle: Long): Long {
            var now = 5000L + settle
            while (window.open(now)) now += window.pollDelay(now)
            return now - 5000L - settle
        }
        assertEquals(1200L, waitAfter(0))
        assertEquals(950L, waitAfter(250))
        assertEquals(1L, waitAfter(1199))
        assertEquals(0L, waitAfter(1200))
        assertEquals(0L, waitAfter(1800))
        assertTrue(window.open(5650))
        assertFalse(window.open(6200))
    }

    @Test fun nextActionStopsForAPromptAndroidHidesFromAccessibility() {
        // API 37: the prompt is the focused window with no readable root. The watch cannot verify
        // its owner, so only the first action after the launch stops, once.
        assertTrue(promptStillInFront(watchLeft = false, controllerInFront = false, hiddenPrompt = true))
        // A readable controller still needs the watch's answer, as before.
        assertTrue(promptStillInFront(watchLeft = true, controllerInFront = true, hiddenPrompt = false))
        assertFalse(promptStillInFront(watchLeft = false, controllerInFront = true, hiddenPrompt = false))
        assertFalse(promptStillInFront(watchLeft = true, controllerInFront = false, hiddenPrompt = false))
        assertFalse(promptStillInFront(watchLeft = false, controllerInFront = false, hiddenPrompt = false))
    }

    @Test fun requiresExactOwner() {
        assertTrue(isController("com.google.android.permissioncontroller"))
        assertTrue(isController("com.android.permissioncontroller"))
        assertFalse(isController("com.android.permissioncontroller.fake"))
        assertFalse(isController(null))
    }

    @Test fun onlyExactNotificationRequestForThisApp() {
        val expected = "Allow Notes to send you notifications?"
        val template = "Allow <b>%1\$s</b> to send you notifications?"
        assertTrue(matchesNotification(expected, notificationText(template, "Notes")))
        assertFalse(matchesNotification(expected, notificationText(expected, "Other")))
        assertTrue(matchesNotification(expected, expected))
        assertFalse(matchesNotification("Allow Notes to access your contacts?", expected))
        assertFalse(matchesNotification("Allow Other Notes to send you notifications?", expected))
        assertFalse(matchesNotification("Allow", expected))
        assertFalse(matchesNotification("", ""))
        assertTrue(matchesNotification("السماح لـ\u2066Notes\u2069 بإرسال إشعارات؟", "السماح لـNotes بإرسال إشعارات؟"))
    }
}
