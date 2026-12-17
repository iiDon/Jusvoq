package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APP = "app.example.notes"
private const val CONTROLLER = "com.google.android.permissioncontroller"

/** A fake clock and screen. Time moves only when the watch sleeps. */
private class FakeScreen(var now: Long, private val events: List<Pair<Long, String?>> = emptyList()) : LaunchScreen {
    val log = mutableListOf<String>()
    var clicks = 0
    var answered: String? = null
    var permittedNow = true
    var gate: CompletableDeferred<Unit>? = null
    var beforeTouch: () -> Unit = {}
    var verifies = true

    override fun now() = now
    override suspend fun sleep(ms: Long) {
        now += ms
        yield()
    }
    override fun permitted() = permittedNow
    override fun live() = permittedNow
    override fun front(): String? =
        answered ?: events.lastOrNull { it.first <= now }?.second ?: APP

    override suspend fun allow(window: LaunchWindow, touch: (() -> Boolean) -> Boolean) {
        gate?.await()
        if (!verifies) return
        beforeTouch()
        val clicked = touch {
            // The real screen refuses to press once the window has closed.
            if (!window.open(now)) return@touch false
            clicks++
            log += "allow@$now"
            true
        }
        if (clicked) answered = APP
    }
}

class LaunchWatchTest {
    // Content appeared at 1000 ms. Settling ended at 1250 ms, when the tool returns.
    private fun window() = LaunchWindow(1000L, firstContent = 1000L)

    @Test fun noPromptReturnsAtOnceAndTheNextActionWaitsOnlyForTheWindow() = runBlocking {
        val screen = FakeScreen(1250L)
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        var ended = -1L
        watch.start(APP, window(), screen) { ended = screen.now }
        // The launch returns without waiting: no time passed and the watch is still pending.
        assertEquals(1250L, screen.now)
        assertTrue(watch.active)
        assertFalse(watch.await())
        // The window closes at 1700 ms. The watch then looks for 300 ms more, without pressing.
        assertEquals(2000L, ended)
        assertEquals(2000L, screen.now)
        assertEquals(0, screen.clicks)
        assertFalse(watch.active)
    }

    @Test fun latePromptIsAnsweredBeforeTheNextActionAndTheNextReadSeesIt() = runBlocking {
        val screen = FakeScreen(1250L, listOf(1650L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        assertEquals(0, screen.clicks)
        // The next action waits for the watch, which answers the 650 ms prompt.
        assertFalse(watch.await())
        screen.log += "next action, front=${screen.front()}"
        assertEquals(1, screen.clicks)
        assertTrue(screen.log[0].startsWith("allow@"))
        assertTrue(screen.log[0].removePrefix("allow@").toLong() in 1650L until 2200L)
        assertEquals("next action, front=$APP", screen.log[1])
    }

    @Test fun unansweredPromptStopsOnlyTheFirstNextAction() = runBlocking {
        val screen = FakeScreen(1250L, listOf(1500L to CONTROLLER)).apply { verifies = false }
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        // A screen read waits but leaves the answer for the next action.
        assertFalse(watch.await())
        assertEquals(0, screen.clicks)
        // The person had six seconds to respond to a prompt we may not answer.
        assertTrue(screen.now >= 1500L + 6000L)
        assertTrue(watch.await(consume = true))
        assertFalse(watch.await(consume = true))
    }

    @Test fun promptShownJustAfterTheWindowClosesStillStopsTheNextAction() = runBlocking {
        // The window closed at 1700 ms. The prompt takes the screen at 1750 ms, but the tree only shows it later.
        val screen = FakeScreen(1250L, listOf(1750L to CONTROLLER)).apply { verifies = false }
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        assertFalse(watch.await())
        assertEquals(0, screen.clicks)
        assertTrue(watch.await(consume = true))
    }

    @Test fun lagAfterTheWindowNeverPressesOutsideIt() = runBlocking {
        // Past the 1200 ms limit from the start of the launch the real press is refused.
        val screen = FakeScreen(2250L, listOf(2350L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, LaunchWindow(1000L, firstContent = 1000L), screen)
        assertFalse(watch.await())
        assertEquals(0, screen.clicks)
    }

    @Test fun latePromptAfterCancelIsLeftAlone() = runBlocking {
        val screen = FakeScreen(1250L, listOf(1650L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        watch.cancel()
        screen.now = 1680L
        repeat(5) { yield() }
        assertFalse(watch.await())
        assertFalse(watch.active)
        assertEquals(0, screen.clicks)
        assertEquals(CONTROLLER, screen.front())
    }

    @Test fun stopWhileVerifyingNeverTouches() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val screen = FakeScreen(1250L, listOf(1400L to CONTROLLER)).apply { this.gate = gate }
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        while (screen.now < 1400L) yield()
        yield()
        watch.cancel()
        gate.complete(Unit)
        repeat(5) { yield() }
        assertEquals(0, screen.clicks)
        assertFalse(watch.await())
    }

    @Test fun stopBetweenTheLastCheckAndTheTouchNeverTouches() = runBlocking {
        val screen = FakeScreen(1250L, listOf(1400L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        // A stop from another thread can arrive after every suspension point.
        screen.beforeTouch = { watch.cancel() }
        watch.start(APP, window(), screen)
        while (watch.active) yield()
        assertEquals(0, screen.clicks)
        assertFalse(watch.await())
    }

    @Test fun twoLaunchesInARowWatchOnlyTheirOwnWindow() = runBlocking {
        val first = FakeScreen(1250L, listOf(1600L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), first)
        val before = watch.generation
        // The second launch is an action: it waits for the first watch.
        assertFalse(watch.await())
        assertEquals(1, first.clicks)
        val second = FakeScreen(5250L)
        watch.start(APP, LaunchWindow(5000L, firstContent = 5000L), second)
        assertEquals(before + 1, watch.generation)
        assertFalse(watch.await())
        assertEquals(6000L, second.now)
        assertEquals(0, second.clicks)
        assertEquals(1, first.clicks)
    }

    @Test fun aNewLaunchReplacesAWatchThatWasNotAwaited() = runBlocking {
        val first = FakeScreen(1250L, listOf(1600L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), first)
        watch.start(APP, LaunchWindow(1300L, firstContent = 1300L), FakeScreen(1550L))
        first.now = 1650L
        assertFalse(watch.await())
        assertEquals(0, first.clicks)
    }

    @Test fun aFailingReadEndsTheWatchQuietly() = runBlocking {
        val screen = object : LaunchScreen by FakeScreen(1250L) {
            override fun front(): String = throw IllegalStateException("binder died")
        }
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        var ended = false
        watch.start(APP, window(), screen) { ended = true }
        assertFalse(watch.await(consume = true))
        assertTrue(ended)
    }

    @Test fun lostPermissionEndsTheWatchWithoutTouching() = runBlocking {
        val screen = FakeScreen(1250L, listOf(1650L to CONTROLLER))
        val watch = LaunchWatch(CoroutineScope(coroutineContext))
        watch.start(APP, window(), screen)
        screen.permittedNow = false
        assertFalse(watch.await())
        assertEquals(0, screen.clicks)
        assertEquals(1250L, screen.now)
    }
}
