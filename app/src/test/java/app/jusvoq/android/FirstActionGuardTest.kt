package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fake clock and a fake window list. Time moves only when the guard sleeps. */
private class FakeFocus(var now: Long, private val changes: List<Pair<Long, Focus>> = emptyList()) : FocusScreen {
    var reads = 0
    override fun now() = now
    override suspend fun sleep(ms: Long) { now += ms }
    override fun focus(): Focus {
        reads++
        return changes.lastOrNull { it.first <= now }?.second ?: Focus.TARGET
    }
}

class FirstActionGuardTest {
    // Content appeared at 1000 ms and the launch tool returned at 1250 ms.
    private val until = firstActionUntil(firstContent = 1000L, settled = 1250L)

    @Test fun theHoldEndsAtTheEndOfThePromptWindowPlusTheListLag() {
        assertEquals(1000L + LATE_PROMPT_MS + PROMPT_SEEN_LAG_MS, until)
        // Without content, the window counts from the end of settling.
        assertEquals(1250L + LATE_PROMPT_MS + PROMPT_SEEN_LAG_MS, firstActionUntil(null, 1250L))
    }

    @Test fun noPromptAnActionRightAfterTheLaunchWaitsOnlyUntilTheHorizon() = runBlocking {
        val screen = FakeFocus(1250L)
        assertEquals(Guard.CLEAR, holdFirstAction(screen, until))
        assertTrue(screen.now in until until until + 50)
    }

    @Test fun noPromptAnActionAfterTheHorizonIsNotDelayed() = runBlocking {
        val screen = FakeFocus(until + 400)
        assertEquals(Guard.CLEAR, holdFirstAction(screen, until))
        assertEquals(until + 400, screen.now)
    }

    @Test fun aHiddenPromptAlreadyListedStopsAtOnce() = runBlocking {
        val screen = FakeFocus(1250L, listOf(0L to Focus.HIDDEN))
        assertEquals(Guard.HIDDEN, holdFirstAction(screen, until))
        assertEquals(1250L, screen.now)
    }

    @Test fun aReadableControllerStopsAtOnce() = runBlocking {
        val screen = FakeFocus(1300L, listOf(1300L to Focus.CONTROLLER))
        assertEquals(Guard.CONTROLLER, holdFirstAction(screen, until))
    }

    @Test fun theAppLosingFocusDuringTheHoldStopsBeforeThePromptIsListed() = runBlocking {
        // Seen on API 37: focus leaves the app, and the hidden window is listed seconds later.
        val screen = FakeFocus(1250L, listOf(1900L to Focus.NONE, 5000L to Focus.HIDDEN))
        assertEquals(Guard.HIDDEN, holdFirstAction(screen, until))
        assertEquals(1900L + FOCUS_RESOLVE_MS, screen.now)
    }

    @Test fun focusLostJustBeforeTheHorizonStillStops() = runBlocking {
        val screen = FakeFocus(1250L, listOf(until - 10 to Focus.NONE))
        assertEquals(Guard.HIDDEN, holdFirstAction(screen, until))
    }

    @Test fun aSwitchBetweenTheAppsOwnScreensDoesNotStop() = runBlocking {
        val screen = FakeFocus(1250L, listOf(1500L to Focus.NONE, 1800L to Focus.TARGET))
        assertEquals(Guard.CLEAR, holdFirstAction(screen, until))
        assertTrue(screen.now >= until)
    }

    @Test fun anotherReadableWindowIsLeftToTheActionsOwnChecks() = runBlocking {
        val screen = FakeFocus(1250L, listOf(1400L to Focus.OTHER))
        assertEquals(Guard.CLEAR, holdFirstAction(screen, until))
        assertTrue(screen.now >= until)
    }

    /**
     * The race this closes. A prompt is on the screen at any moment up to the end of the window,
     * and the list shows the app losing focus up to [PROMPT_SEEN_LAG_MS] later. An action sent
     * at once after the launch, or at any time after, is never let through.
     */
    @Test fun aPromptOnTheScreenByTheWindowEndNeverLetsTheFirstActionThrough() = runBlocking {
        val windowEnd = 1000L + LATE_PROMPT_MS
        for (shown in 1250L..windowEnd step 10) {
            for (lag in 0L..PROMPT_SEEN_LAG_MS step 25) {
                for (start in listOf(1250L, shown, shown + lag / 2, shown + lag)) {
                    val screen = FakeFocus(start, listOf(shown + lag to Focus.NONE, shown + lag + 2000 to Focus.HIDDEN))
                    assertNotEquals("shown=$shown lag=$lag start=$start", Guard.CLEAR, holdFirstAction(screen, until))
                }
            }
        }
    }

    @Test fun rightBeforeTheTouchAReadableAppGoesAtOnce() = runBlocking {
        val screen = FakeFocus(3000L)
        assertEquals(Guard.CLEAR, checkFocus(screen))
        assertEquals(3000L, screen.now)
        assertEquals(1, screen.reads)
    }

    @Test fun rightBeforeTheTouchAPromptThatTookFocusStopsIt() = runBlocking {
        assertEquals(Guard.HIDDEN, checkFocus(FakeFocus(3000L, listOf(0L to Focus.HIDDEN))))
        assertEquals(Guard.CONTROLLER, checkFocus(FakeFocus(3000L, listOf(0L to Focus.CONTROLLER))))
        val gone = FakeFocus(3000L, listOf(0L to Focus.NONE))
        assertEquals(Guard.HIDDEN, checkFocus(gone))
        assertEquals(3000L + FOCUS_RESOLVE_MS, gone.now)
    }

    @Test fun afterTheActionANewScreenOfTheAppIsNotAPrompt() = runBlocking {
        val screen = FakeFocus(3000L, listOf(0L to Focus.NONE, 3200L to Focus.TARGET))
        assertEquals(Guard.CLEAR, checkFocus(screen))
        assertEquals(3200L, screen.now)
        assertEquals(Guard.CLEAR, checkFocus(FakeFocus(3000L, listOf(0L to Focus.OTHER))))
    }

    @Test fun afterTheActionAPromptThatCameUpIsReported() = runBlocking {
        val screen = FakeFocus(3000L, listOf(0L to Focus.NONE, 3300L to Focus.HIDDEN))
        assertEquals(Guard.HIDDEN, checkFocus(screen))
        assertEquals(3300L, screen.now)
    }

    // ---- the guard lasts until an action gets through ----

    /** Runs one action the way PhoneControl does: guarded only while the launch is still remembered. */
    private class Launch(val screen: FocusScreen, val until: Long) {
        var guarded = true
        fun skip(ms: Long) { (screen as FakeFocus).now += ms }
        var relaunched = false
        var page: Focus? = null
        val touched = mutableListOf<String>()
        val stops = mutableListOf<Pair<Guard, String?>>()

        suspend fun action(name: String, body: suspend () -> Unit = {}): String {
            val act: suspend () -> String = { body(); touched += name; name }
            if (!guarded) return act()
            return guardFirstAction(screen, until, { guard, ran -> stops += guard to ran; PromptStop("prompt") },
                { guarded = false }, { relaunched }, { page?.let { ScreenSettle.came(screen::now) { screen.focus() == it } } == true }, act)
        }
    }

    @Test fun anActionRepeatedAfterAStopIsStoppedAgainWhileThePromptIsUp() = runBlocking {
        val launch = Launch(FakeFocus(1250L, listOf(1500L to Focus.NONE, 5000L to Focus.HIDDEN)), until)
        repeat(3) {
            assertThrows(PromptStop::class.java) { runBlocking { launch.action("press") } }
            launch.skip(1000)
        }
        assertEquals(emptyList<String>(), launch.touched)
        // The person answered it, so the app has focus again.
        val answered = Launch(FakeFocus(9000L), until)
        assertEquals("press", answered.action("press"))
        assertFalse(answered.guarded)
    }

    @Test fun aCorrectionDuringTheHoldLeavesTheNextActionGuarded() = runBlocking {
        val launch = Launch(FakeFocus(1250L, listOf(1900L to Focus.NONE)), until)
        val cancelled = object : FocusScreen by launch.screen {
            override suspend fun sleep(ms: Long) = throw CancellationException("corrected")
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { guardFirstAction(cancelled, until, { _, _ -> PromptStop("prompt") }, { launch.guarded = false }, { false }) { "press" } }
        }
        assertTrue(launch.guarded)
        assertThrows(PromptStop::class.java) { runBlocking { launch.action("press") } }
        assertEquals(emptyList<String>(), launch.touched)
    }

    @Test fun aPromptThatCameUpAsTheActionRanKeepsTheGuard() = runBlocking {
        val launch = Launch(FakeFocus(until, listOf(until + 1 to Focus.HIDDEN)), until)
        assertThrows(PromptStop::class.java) { runBlocking { launch.action("press") { launch.skip(100) } } }
        assertEquals(listOf<Pair<Guard, String?>>(Guard.HIDDEN to "press"), launch.stops)
        assertTrue(launch.guarded)
    }

    @Test fun aSlowPageIsNotTakenForAHiddenPrompt() {
        // Nothing has the focus, then an empty window does, then the page is there. A page that never comes stays a stop.
        fun run(comes: Long?): Pair<String?, Launch> {
            val time = VirtualTime()
            val changes = listOf(until + 1 to Focus.NONE, until + 400 to Focus.HIDDEN) + listOfNotNull(comes?.let { until + it to Focus.TARGET })
            val focus = object : FocusScreen {
                override fun now() = until + time.now
                override suspend fun sleep(ms: Long) = kotlinx.coroutines.delay(ms)
                override fun focus() = changes.lastOrNull { it.first <= now() }?.second ?: Focus.OTHER
            }
            val launch = Launch(focus, until).apply { page = Focus.TARGET }
            var said: String? = null
            kotlinx.coroutines.CoroutineScope(time).launch { said = try { launch.action("settings wifi") { kotlinx.coroutines.delay(100) } } catch (_: PromptStop) { null } }
            time.run()
            return said to launch
        }
        val (said, launch) = run(1_200)
        assertEquals("settings wifi", said)
        assertEquals(emptyList<Pair<Guard, String?>>(), launch.stops)
        assertTrue("The app can still ask", launch.guarded)
        val (never, stopped) = run(null)
        assertEquals(null, never)
        assertEquals(listOf<Pair<Guard, String?>>(Guard.HIDDEN to "settings wifi"), stopped.stops)
    }

    @Test fun openingAnAppLeavesItsPromptToItsOwnLaunch() = runBlocking {
        // The old guard is still held when the next command opens an app that asks at once.
        val launch = Launch(FakeFocus(until, listOf(until + 1 to Focus.HIDDEN)), until)
        assertEquals("open", launch.action("open") { launch.relaunched = true; launch.skip(100) })
        assertEquals(emptyList<Pair<Guard, String?>>(), launch.stops)
        assertTrue(launch.guarded)
    }

    @Test fun anOrdinaryFailureWithNoPromptEndsTheGuardAndKeepsItsOwnError() = runBlocking {
        val launch = Launch(FakeFocus(until), until)
        val error = assertThrows(ActionFailed::class.java) {
            runBlocking { launch.action("press") { throw ActionFailed("not on screen") } }
        }
        assertEquals("not on screen", error.message)
        assertFalse(launch.guarded)
    }
}
