package app.jusvoq.android

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #76. The real [Chat] turn loop, real request builders, real provider adapters and the real
 * OkHttp stack run against a fake device and a scripted provider. The foreground changes at each
 * point of a turn. Failure messages carry counts and scenario names, never the sentinel text.
 */
class PrivateChatBoundaryTest {
    @Before @After fun resetSession() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private inline fun scenarios(block: (Transport, Point, Event) -> Unit) {
        for (t in Transport.entries) for (p in Point.entries) for (e in Event.entries) {
            resetSession()
            block(t, p, e)
        }
    }

    /** A reply may still be shown only when the turn ran entirely away from the app and saw nothing. */
    private fun awayFromStart(p: Point, e: Event) = p == Point.Before && e != Event.Lock && e != Event.Reconnect

    /** Spoken and shown once for a dropped request. A lock or a new session stays silent. */
    private fun told(p: Point, e: Event) =
        if (p == Point.Before || e == Event.Lock || e == Event.Reconnect) 0 to 0 else 1 to 1

    @Test fun baselineReadsTheSelectedAppAndPublishesThroughEveryTransport() = runBlocking {
        for (t in Transport.entries) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.ask("What is on the screen?")
            assertEquals("$t", emptyList<String>(), rig.violations(allowAwayReply = true))
            assertEquals("$t", 2, rig.provider.sent.size)
            assertTrue("$t", rig.provider.sent.all { it.readable })
            assertTrue("$t", ALLOWED in rig.provider.sent[1].wire)
            assertEquals("$t", listOf("screen"), rig.hands.dispatched)
            assertTrue("$t", rig.published().any { ALLOWED in it })
            assertEquals("$t", 0 to 0, rig.dropped())
        }
    }

    @Test fun theDroppedSentenceIsFixedAndFollowsTheLanguageAndTheReplyStyle() = runBlocking {
        assertEquals("The screen changed, so I dropped that request. Ask again.", Chat.DROPPED_EN)
        assertEquals("\u062a\u063a\u064a\u0651\u0631\u062a \u0627\u0644\u0634\u0627\u0634\u0629\u060c " +
            "\u0641\u062a\u0631\u0643\u062a \u0637\u0644\u0628\u0643. " +
            "\u0627\u0637\u0644\u0628\u0647 \u0645\u0631\u0629 \u062b\u0627\u0646\u064a\u0629.", Chat.DROPPED_AR)
        for (english in listOf(true, false)) for (style in listOf("spoken", "quiet", "silent")) {
            resetSession()
            val rig = Rig(Transport.Gemini, scope = this, english = english, quiet = style == "quiet", silent = style == "silent")
            rig.arm(Point.InFlight2, Event.SwitchApp)
            rig.ask("What is on the screen?")
            val text = if (english) Chat.DROPPED_EN else Chat.DROPPED_AR
            assertEquals("$english/$style", listOf(text), rig.agentLines())
            assertEquals("$english/$style", if (style == "spoken") listOf(text) else emptyList(), rig.spoken.map { it.first })
            assertEquals("$english/$style", emptyList<String>(), rig.violations())
        }
    }

    @Test fun theDroppedSentenceDoesNotDependOnTheModelsReply() = runBlocking {
        for (t in Transport.entries) for (text in listOf("[silent]", "stale words", ALLOWED)) for (p in listOf(Point.InFlight1, Point.BeforePublish)) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.script(ScriptedReply(text = text))
            rig.arm(p, Event.SwitchApp)
            rig.ask("What is on the screen?")
            assertEquals("$t/$p", 1 to 1, rig.dropped())
            assertEquals("$t/$p", listOf(Chat.DROPPED_EN), rig.agentLines())
            assertEquals("$t/$p", emptyList<String>(), rig.violations())
        }
    }

    @Test fun aDroppedRequestStaysSilentWhenTheUserEndedOrReplacedItOrThePhoneWasLocked() = runBlocking {
        val causes = mapOf<String, (Rig) -> Unit>(
            "stopped" to { it.chat.stop() },
            "stopped by words" to { it.chat.ask("stop") },
            "muted" to { Call.update { s -> s.withMute(true) } },
            "muted and unmuted" to { Call.update { s -> s.withMute(true).withMute(false) } },
            "hung up" to { Call.update { CallState() } },
            "locked" to { it.fire(Event.Lock) },
            "locked and unlocked" to { it.fire(Event.Lock); it.device.restore(Event.Lock) },
        )
        for (t in Transport.entries) for ((name, cause) in causes) for (switchFirst in listOf(true, false)) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.provider.inFlight[1] = {
                if (switchFirst) rig.fire(Event.SwitchApp)
                cause(rig)
                if (!switchFirst) rig.fire(Event.SwitchApp)
            }
            rig.ask("What is on the screen?")
            assertEquals("$t/$name/$switchFirst", 0 to 0, rig.dropped())
            assertEquals("$t/$name/$switchFirst", emptyList<String>(), rig.violations())
            assertEquals("$t/$name/$switchFirst", 1, rig.provider.sent.size)
        }
    }

    @Test fun aReplacedRequestIsNotReportedAndItsReplacementIsReportedOnceIfItIsDroppedToo() = runBlocking {
        for (t in Transport.entries) for (dropBoth in listOf(false, true)) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.script(ScriptedReply(text = "stale"), ScriptedReply(text = "fresh"))
            rig.provider.inFlight[1] = {
                rig.fire(Event.SwitchApp)
                rig.device.restore(Event.SwitchApp)
                rig.chat.ask("Something else")
            }
            if (dropBoth) rig.provider.inFlight[2] = { rig.fire(Event.SwitchApp) }
            rig.ask("What is on the screen?")
            assertEquals("$t/$dropBoth", 2, rig.provider.sent.size)
            assertEquals("$t/$dropBoth", if (dropBoth) 1 to 1 else 0 to 0, rig.dropped())
            assertEquals("$t/$dropBoth", if (dropBoth) emptyList() else listOf("fresh", "fresh"), rig.published())
            assertEquals("$t/$dropBoth", emptyList<String>(), rig.violations(allowAwayReply = !dropBoth))
        }
    }

    @Test fun switchingAtAnyPointKeepsUnrelatedAndStaleContentOffTheWireAndTheScreen() = runBlocking {
        val checked = mutableListOf<String>()
        scenarios { t, p, e ->
            val rig = Rig(t, scope = this)
            rig.arm(p, e)
            rig.ask("What is on the screen?")
            assertTrue("$t/$p/$e: the switch never happened", rig.fired)
            assertEquals("$t/$p/$e", emptyList<String>(), rig.violations(awayFromStart(p, e)))
            assertEquals("$t/$p/$e told", told(p, e), rig.dropped())
            checked += "$t/$p/$e"
        }
        assertEquals(Transport.entries.size * Point.entries.size * Event.entries.size, checked.size)
    }

    // Requests that legitimately left before the switch, and tools that had already started.
    private val requestsSent = mapOf(Point.AfterObservation to 0, Point.InFlight1 to 1, Point.BeforeTool to 1,
        Point.AfterTool to 1, Point.InFlight2 to 2, Point.BeforePublish to 2)
    private val toolsStarted = mapOf(Point.AfterObservation to 0, Point.InFlight1 to 0, Point.BeforeTool to 1,
        Point.AfterTool to 1, Point.InFlight2 to 1, Point.BeforePublish to 1)

    @Test fun nothingIsSentOrRunAfterTheSwitchOnceTheSelectedWindowWasLeft() = runBlocking {
        scenarios { t, p, e ->
            if (p == Point.Before) return@scenarios
            val rig = Rig(t, scope = this)
            rig.arm(p, e)
            rig.ask("What is on the screen?")
            assertEquals("$t/$p/$e requests", requestsSent.getValue(p), rig.provider.sent.size)
            assertEquals("$t/$p/$e tools", toolsStarted.getValue(p), rig.hands.dispatched.size)
            assertEquals("$t/$p/$e writes", 0, rig.writes.size)
            assertEquals("$t/$p/$e published", 0, rig.published().size)
        }
    }

    @Test fun toolReadStartedAwayReturnsUnavailableNotTheSelectedAppText() = runBlocking {
        for (t in Transport.entries) for (e in Event.entries) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.arm(Point.BeforeTool, e)
            rig.ask("What is on the screen?")
            assertEquals("$t/$e", 1, rig.hands.results.size)
            val result = JSONObject(rig.hands.results.single())
            assertEquals("$t/$e", "Screen unavailable", result.getString("screen"))
            assertFalse("$t/$e", ALLOWED in result.toString())
        }
    }

    @Test fun theAllowedScreenIsReadableAgainAfterReturningToTheSelectedApp() = runBlocking {
        scenarios { t, p, e ->
            val rig = Rig(t, scope = this)
            rig.arm(p, e)
            rig.ask("What is on the screen?")
            val earlier = rig.provider.sent.size
            // Return: undo the device change. A reconnect gets a fresh session and a fresh chat.
            rig.device.restore(e)
            val back = if (e == Event.Reconnect) Rig(t, rig.device, Call.access, this) else rig
            if (back === rig) {
                rig.script(ScriptedReply(calls = listOf("screen" to JSONObject())), ScriptedReply(describe = true))
            }
            back.spoken.clear()
            back.ask("And now?")
            val fresh = back.provider.sent.drop(if (back === rig) earlier else 0)
            assertEquals("$t/$p/$e fresh requests", 2, fresh.size)
            assertTrue("$t/$p/$e readable", fresh.all { it.readable })
            assertTrue("$t/$p/$e text back", fresh.any { ALLOWED in it.wire })
            assertFalse("$t/$p/$e unrelated", fresh.any { UNRELATED in it.wire })
            assertTrue("$t/$p/$e reply", back.published().any { ALLOWED in it })
            assertEquals("$t/$p/$e", emptyList<String>(), back.violations(allowAwayReply = true).filterNot {
                it.startsWith("a reply was published")
            })
        }
    }

    @Test fun aSwitchBeforeInferenceCancelsTheRequestEvenWhenAnotherAppLooksIdentical() = runBlocking {
        // Leaving and coming back is still a different window generation.
        for (t in Transport.entries) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.hands.afterObservation = {
                rig.fire(Event.SwitchApp)
                rig.device.restore(Event.SwitchApp)
            }
            rig.ask("What is on the screen?")
            assertEquals("$t", 0, rig.provider.sent.size)
            assertEquals("$t", emptyList<String>(), rig.published())
            assertEquals("$t", 1 to 1, rig.dropped())
        }
    }

    @Test fun anUnguardedRouteIsCaughtByTheChecks() = runBlocking {
        // Canary: if the provider ignored the guard, the same checks must report the leak.
        for (t in Transport.entries) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.provider.ignoreGuard = true
            rig.arm(Point.AfterObservation, Event.SwitchApp)
            rig.ask("What is on the screen?")
            val found = rig.violations()
            assertTrue("$t $found", found.any { "selected-app text sent while away" in it })
        }
    }

    @Test fun aHostilePictureIsNeverForwardedFromAPrivateSession() = runBlocking {
        for (t in Transport.entries) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.ask("What is on the screen?")
            assertEquals("$t", 0, rig.device.screenshots)
            assertTrue("$t", rig.provider.sent.none { s -> Rig.IMAGE_MARKERS.any { it in s.wire } })
        }
    }

    @Test fun everyToolOutsideScreenAndHangUpIsRefusedBeforeItCanRun() = runBlocking {
        val names = (0 until Agent.toolCatalog().length()).map { Agent.toolCatalog().getJSONObject(it).getString("name") }
            .filterNot { it == "screen" || it == "end_call" } + "unknown_tool"
        // find, check and task are the only callers of the streaming planner. They must not be reachable.
        assertTrue(names.containsAll(listOf("find", "check", "task", "act", "settings", "find_contact", "remember")))
        for (t in Transport.entries) for (name in names) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.script(ScriptedReply(calls = listOf(name to JSONObject().put("text", "model chosen words"))), ScriptedReply(describe = true))
            rig.ask("Do something")
            assertEquals("$t/$name", emptyList<String>(), rig.violations(allowAwayReply = true))
            assertEquals("$t/$name", 0, rig.hands.dispatched.size)
            assertTrue("$t/$name", "No tools ran" in rig.provider.sent.last().wire)
        }
    }

    @Test fun mixedBatchesRunNothing() = runBlocking {
        val screen = "screen" to JSONObject()
        val batches = listOf(
            listOf(screen, "end_call" to JSONObject()),
            listOf("end_call" to JSONObject(), screen),
            listOf(screen, "act" to JSONObject()),
            listOf("act" to JSONObject(), screen),
        )
        for (t in Transport.entries) for (batch in batches) {
            resetSession()
            val rig = Rig(t, scope = this)
            rig.script(ScriptedReply(calls = batch), ScriptedReply(describe = true))
            rig.ask("Do something")
            assertEquals("$t", 0, rig.hands.dispatched.size)
            assertEquals("$t", 0, rig.hangUps.size)
            assertEquals("$t", 0, rig.hands.effects.size)
            assertTrue("$t", "No tools ran" in rig.provider.sent.last().wire)
        }
    }

    @Test fun aScheduledHangUpIsWithdrawnByAnySwitchButEndsTheSessionWhenNothingChanged() = runBlocking {
        for (t in Transport.entries) {
            resetSession()
            val quiet = Rig(t, scope = this)
            quiet.script(ScriptedReply(text = "Goodbye", calls = listOf("end_call" to JSONObject())))
            quiet.ask("Hang up")
            assertEquals("$t", 1, quiet.hangUps.size)
            assertTrue("$t", quiet.pendingEnd.consume(quiet.hangUps.single()))
            for (e in Event.entries) {
                resetSession()
                val rig = Rig(t, scope = this)
                rig.script(ScriptedReply(text = "Goodbye", calls = listOf("end_call" to JSONObject())))
                rig.ask("Hang up")
                val ticket = rig.hangUps.single()
                rig.fire(e)
                assertFalse("$t/$e", rig.pendingEnd.consume(ticket))
                assertEquals("$t/$e", 0, rig.hands.dispatched.size)
            }
        }
    }

    @Test fun theHarnessCanSeeAPersistentWriteSoZeroInAPrivateSessionMeansSomething() = runBlocking {
        for (t in Transport.entries) {
            resetSession()
            val control = Rig(t, access = SessionAccess(), scope = this, readOnly = false)
            control.script(ScriptedReply(text = "Noted."))
            control.ask("Hello there")
            assertEquals("$t", 1, control.writes.size)
            val private = Rig(t, scope = this)
            private.ask("Hello there")
            assertEquals("$t", 0, private.writes.size)
        }
    }

    @Test fun readOnlyDeclarationsOfferNoToolThatReachesTheStreamingPlanner() {
        val names = ReadOnlyTools.declarations(Agent.toolCatalog()).let { d ->
            (0 until d.length()).map { d.getJSONObject(it).getString("name") }
        }
        assertEquals(listOf("screen", "end_call"), names)
    }

    @Test fun systemLogOnlyCarriesLengths() {
        assertEquals("Agent event (${UNRELATED.length} chars)", agentEventLog(UNRELATED))
        val root = File("src/main/java/app/jusvoq/android")
        assertTrue("run from the app module", root.isDirectory)
        // Words that name screen, reply or tool content. None may be interpolated into a log message.
        val risky = Regex("""\$\{?(text|label|labels|screen|reply|answer|args|result|what|elements|said|heard|description|transcript)\b""")
        var calls = 0
        for (file in root.walk().filter { it.extension == "kt" }) {
            val source = file.readText()
            var from = source.indexOf("Log.")
            while (from >= 0) {
                val open = source.indexOf('(', from)
                var depth = 0
                var i = open
                while (i < source.length) {
                    if (source[i] == '(') depth++ else if (source[i] == ')' && --depth == 0) break
                    i++
                }
                val call = source.substring(from, i + 1)
                if (Regex("""^Log\.[dviwe]\(""").containsMatchIn(call)) {
                    calls++
                    assertFalse("${file.name}: $call", risky.containsMatchIn(call))
                }
                from = source.indexOf("Log.", i)
            }
        }
        assertTrue("found $calls log calls", calls >= 10)
    }
}
