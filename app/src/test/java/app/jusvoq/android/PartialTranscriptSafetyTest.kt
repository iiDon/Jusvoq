package app.jusvoq.android

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/**
 * Issue #7. Partial transcripts may only prepare local, reversible context.
 * The rig mirrors the gate in SystemSpeech: a recognizer, a listener per cycle, and the
 * canHear rule (not closed, muted or speaking). Every sink that could act counts calls.
 */
class PartialTranscriptSafetyTest {
    private class Mic {
        lateinit var route: SpeechRoute<Mic>
        var destroyed = false
    }

    private class Rig {
        val finals = mutableListOf<SpeechDraft.Final>()
        val mics = mutableListOf<Mic>()
        var clockReads = 0
        var closed = false
        var muted = false
        var speaking = false
        val cycles = RecognitionCycles<Mic>(
            create = { Mic().also(mics::add) },
            destroy = { it.destroyed = true },
            now = { clockReads++.toLong() },
        )

        fun canHear() = !closed && !muted && !speaking

        fun listen(): SpeechRoute<Mic> {
            cycles.start { mic, cycle -> mic.route = SpeechRoute(cycles, cycle, ::canHear, finals::add) }
            return mics.last().route
        }

        fun mute(value: Boolean) { muted = value; if (value) cycles.interrupt() }
        fun speak() { speaking = true; cycles.interrupt() }
        fun touch() = cycles.interrupt()
        fun close() { closed = true; cycles.interrupt() }
    }

    private class Case(val arabic: Boolean, val partial: String, val command: String, val other: String, val otherCommand: String)

    private val cases = listOf(
        Case(false, "Open display settings", "settings display", "Open battery settings", "settings battery"),
        Case(true, "افتح إعدادات الشاشة", "settings display", "افتح إعدادات البطارية", "settings battery"),
        Case(false, "scroll down", "scroll down", "go home", "press home"),
        Case(true, "مرر تحت", "scroll down", "ارجع للشاشة الرئيسية", "press home"),
    )

    // Criterion 1: only reversible, local preparation before the final transcript.

    @Test fun partialsOfEveryKindNeverProduceAFinalOrStartATimer() {
        val rig = Rig()
        val route = rig.listen()
        val heard = listOf(
            "Open", "Open display settings", "STOP NOW!", "one more time", "go home, no, I meant…",
            "Open display settings, no, I meant…", "Open display settings…", "just chatting",
            "افتح", "افتح إعدادات الشاشة", "وَقّف!", "مَرّة أخرى.", "افتح إعدادات الشاشة، لا، قصدي…",
            "افتح إعدادات الشاشة…", "كلام عادي", "", "   ", "x".repeat(300),
        )
        val draft = rig.cycles.draft
        repeat(3) { heard.forEach(route::partial); route.partial(null) }
        assertEquals(0, rig.finals.size)
        assertEquals(0, rig.clockReads) // the dispatch clock starts only at the final
        assertSame(draft, rig.cycles.draft)
        assertTrue(route.live)
    }

    @Test fun preparingAPartialIsPureClassification() {
        for (case in cases) {
            val first = SpeechDraft.Prepared(case.partial)
            val again = SpeechDraft.Prepared(case.partial)
            assertEquals(case.command, first.command)
            assertEquals(first.command, again.command)
            assertEquals(first.stop, again.stop)
            assertEquals(first.repeat, again.repeat)
            assertEquals(first.unfinished, again.unfinished)
        }
    }

    @Test fun onlyTheTerminalResultProducesExactlyOneFinal() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            assertEquals(case.partial, 0, rig.finals.size)
            assertTrue(route.result(case.partial))
            val final = rig.finals.single()
            assertTrue(case.partial, final.reused)
            assertEquals(case.partial, case.command, final.request.command)
            assertFalse(route.result(case.partial))
            assertEquals(case.partial, 1, rig.finals.size)
        }
    }

    // Criterion 2: partial work is discarded.

    private fun discarded(case: Case, event: (Rig) -> Unit) {
        val rig = Rig()
        val old = rig.listen()
        old.partial(case.partial)
        event(rig)
        // Late callbacks of the retired listener, including a final with the very same words.
        old.partial(case.other)
        assertFalse(case.partial, old.result(case.partial))
        assertFalse(case.partial, old.error())
        assertEquals(case.partial, 0, rig.finals.size)
        // The next request starts clean: the discarded draft is not reused.
        rig.speaking = false
        rig.muted = false
        val fresh = rig.listen()
        assertNotSame(old, fresh)
        assertTrue(fresh.result(case.partial))
        val final = rig.finals.single()
        assertFalse(case.partial, final.reused)
        assertEquals(case.partial, case.command, final.request.command)
    }

    @Test fun cancellationDiscardsThePartial() = cases.forEach { discarded(it) { rig -> rig.touch() } }
    @Test fun muteDiscardsThePartial() = cases.forEach { discarded(it) { rig -> rig.mute(true) } }
    @Test fun spokenReplyInterruptionDiscardsThePartial() = cases.forEach { discarded(it) { rig -> rig.speak() } }

    @Test fun sessionReplacementDiscardsThePartialAndNeverReachesTheNewSession() {
        for (case in cases) {
            val oldRig = Rig()
            val old = oldRig.listen()
            old.partial(case.partial)
            oldRig.close()
            val newRig = Rig()
            val fresh = newRig.listen()
            fresh.partial(case.other)
            old.partial(case.partial)
            assertFalse(old.result(case.partial))
            assertEquals(case.partial, 0, oldRig.finals.size)
            assertEquals(case.partial, 0, newRig.finals.size)
            assertTrue(fresh.result(case.other))
            assertEquals(case.otherCommand, newRig.finals.single().request.command)
            assertEquals(case.partial, 0, oldRig.finals.size)
        }
    }

    @Test fun closedSessionDropsEvenAFinalThatArrivesOnItsLiveListener() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            rig.closed = true // closed before the recognizer is destroyed
            assertTrue(route.result(case.partial))
            assertEquals(0, rig.finals.size)
        }
    }

    @Test fun changedDestinationInALaterPartialDiscardsTheEarlierOne() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            route.partial(case.other)
            route.partial(case.partial) // back to the first words, then the final repeats them
            route.partial(case.other)
            assertTrue(route.result(case.partial))
            val final = rig.finals.single()
            assertFalse(case.partial, final.reused)
            assertEquals(case.partial, case.command, final.request.command)
        }
    }

    @Test fun aLaterNonActionablePartialDropsAnEarlierCommand() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            route.partial(case.partial + if (case.arabic) " وبعدين" else " and then")
            route.partial(null)
            assertTrue(route.result(case.partial))
            assertFalse(rig.finals.single().reused)
        }
    }

    @Test fun aFinalThatDiffersFromThePartialIsNeverTreatedAsPrepared() {
        for (case in cases) {
            val qualified = case.partial + if (case.arabic) " بكرة" else " tomorrow"
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            assertTrue(route.result(qualified))
            val final = rig.finals.single()
            assertFalse(qualified, final.reused)
            assertEquals(qualified, qualified, final.request.text)
            assertNull(qualified, final.request.command)
        }
    }

    // Criterion 3: zero actions before the final, including stale callbacks.

    @Test fun lateCallbacksAfterTheFinalCannotCreateASecondFinalOrAPendingCommand() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            assertTrue(route.result(case.partial))
            route.partial(case.other)
            route.partial("stop")
            assertFalse(route.result(case.other))
            assertFalse(route.error())
            assertEquals(case.partial, 1, rig.finals.size)
            // The same recognizer serves the next request. The stale partial must not be reused by it.
            val next = rig.listen()
            assertEquals(1, rig.mics.size)
            assertNotSame(route, next)
            route.partial(case.other)
            route.partial("stop")
            assertFalse(route.result(case.other))
            assertEquals(1, rig.finals.size)
            assertTrue(next.result(case.other))
            assertFalse(rig.finals.last().reused)
            assertEquals(case.otherCommand, rig.finals.last().request.command)
            assertEquals(2, rig.finals.size)
        }
    }

    @Test fun staleCallbacksAfterANewerPartialAndAfterMuteAndResumeDoNothing() {
        for (case in cases) {
            val rig = Rig()
            val old = rig.listen()
            old.partial(case.partial)
            rig.mute(true)
            old.partial(case.partial)
            assertFalse(old.result(case.partial))
            rig.mute(false)
            val fresh = rig.listen()
            assertEquals(2, rig.mics.size)
            assertTrue(rig.mics.first().destroyed)
            fresh.partial(case.other)
            old.partial(case.partial)
            old.partial("stop")
            assertFalse(old.result(case.partial))
            assertFalse(old.error())
            assertEquals(case.partial, 0, rig.finals.size)
            assertTrue(fresh.live)
            assertTrue(fresh.result(case.other))
            assertEquals(1, rig.finals.size)
            assertTrue(rig.finals.single().reused)
            assertEquals(case.otherCommand, rig.finals.single().request.command)
        }
    }

    @Test fun aFinalHeardWhileMutedOrSpeakingIsDroppedEvenIfNothingInterruptedTheCycle() {
        for (case in cases) {
            for (gate in listOf<(Rig) -> Unit>({ it.muted = true }, { it.speaking = true })) {
                val rig = Rig()
                val route = rig.listen()
                route.partial(case.partial)
                gate(rig)
                route.partial(case.other)
                assertTrue(route.result(case.partial))
                assertEquals(0, rig.finals.size)
                assertNull(rig.cycles.draft)
            }
        }
    }

    @Test fun anErrorAfterAPartialDiscardsItAndAnotherFinalCannotRevive() {
        for (case in cases) {
            val rig = Rig()
            val route = rig.listen()
            route.partial(case.partial)
            assertTrue(route.error())
            assertFalse(route.result(case.partial))
            assertEquals(0, rig.finals.size)
            val next = rig.listen()
            assertTrue(next.result(case.partial))
            assertFalse(rig.finals.single().reused)
        }
    }

    // Races between threads.

    @Test fun concurrentFinalsOfOneCycleYieldExactlyOneFinal() {
        for (case in cases) {
            val inside = CountDownLatch(2)
            val draft = SpeechDraft {
                inside.countDown()
                inside.await(1, TimeUnit.SECONDS) // hold the first caller until a second one arrives
                0L
            }
            draft.partial(case.partial)
            val barrier = CyclicBarrier(2)
            val finals = AtomicInteger()
            val threads = List(2) {
                Thread {
                    barrier.await()
                    if (draft.finish(case.partial) != null) finals.incrementAndGet()
                }.apply { start() }
            }
            threads.forEach { it.join(5000) }
            assertEquals(case.partial, 1, finals.get())
        }
    }

    @Test fun cancelFromAnotherThreadNeverLetsAFinalThroughAfterwards() {
        for (case in cases) {
            repeat(200) {
                val draft = SpeechDraft { 0L }
                draft.partial(case.partial)
                val barrier = CyclicBarrier(2)
                var result: SpeechDraft.Final? = null
                val finisher = Thread { barrier.await(); result = draft.finish(case.partial) }.apply { start() }
                barrier.await()
                draft.cancel()
                finisher.join(5000)
                // Whatever won the race, the cycle is over: no later final, with or without the old words.
                draft.partial(case.partial)
                assertNull(draft.finish(case.partial))
                assertTrue(result == null || result!!.request.text == case.partial)
            }
        }
    }

    @Test fun aLatePartialFromAnotherThreadAfterTheFinalIsIgnored() {
        for (case in cases) {
            repeat(200) {
                val draft = SpeechDraft { 0L }
                val barrier = CyclicBarrier(2)
                val late = Thread { barrier.await(); draft.partial(case.other); draft.partial(case.partial) }.apply { start() }
                barrier.await()
                val final = draft.finish(case.partial)
                late.join(5000)
                assertNotNull(final)
                assertNull(draft.finish(case.partial))
                assertNull(draft.finish(case.other))
            }
        }
    }

    @Test fun firstDispatchReportsOnceEvenWhenTwoThreadsRace() {
        val inside = CountDownLatch(2)
        var clock = 0L
        val draft = SpeechDraft {
            if (Thread.currentThread().name.startsWith("dispatch")) {
                inside.countDown()
                inside.await(1, TimeUnit.SECONDS)
            }
            clock
        }
        draft.partial("scroll down")
        val final = checkNotNull(draft.finish("scroll down"))
        val reports = AtomicInteger()
        val barrier = CyclicBarrier(2)
        val threads = List(2) {
            Thread({ barrier.await(); final.firstDispatch { _, _ -> reports.incrementAndGet() } }, "dispatch-$it")
                .apply { start() }
        }
        threads.forEach { it.join(5000) }
        assertEquals(1, reports.get())
    }

    @Test fun twoThreadsStartingTheSameCycleCreateOneRecognizerAndOneListener() {
        val inside = CountDownLatch(2)
        val created = AtomicInteger()
        val listeners = AtomicInteger()
        val cycles = RecognitionCycles<Mic>(
            create = {
                created.incrementAndGet()
                inside.countDown()
                inside.await(1, TimeUnit.SECONDS)
                Mic()
            },
            destroy = { it.destroyed = true },
            now = { 0L },
        )
        val barrier = CyclicBarrier(2)
        List(2) {
            Thread { barrier.await(); cycles.start { _, _ -> listeners.incrementAndGet() } }.apply { start() }
        }.forEach { it.join(5000) }
        assertEquals(1, created.get())
        assertEquals(1, listeners.get())
        assertNotNull(cycles.draft)
    }

    @Test fun aCycleCompletesOnceWhenItsTerminalCallbacksRace() {
        repeat(500) {
            val ended = AtomicInteger()
            val cycles = RecognitionCycles<Mic>({ Mic() }, {}, { 0L }, { ended.incrementAndGet() })
            lateinit var cycle: SpeechDraft
            cycles.start { _, draft -> cycle = draft }
            val barrier = CyclicBarrier(3)
            val wins = AtomicInteger()
            val threads = List(2) {
                Thread { barrier.await(); if (cycles.complete(cycle)) wins.incrementAndGet() }.apply { start() }
            }
            barrier.await()
            threads.forEach { it.join(5000) }
            assertEquals(1, wins.get())
            assertEquals(1, ended.get())
        }
    }

    @Test fun muteFromAnotherThreadRacingAFinalNeverLeavesALiveDraftOrTwoFinals() {
        for (case in cases) {
            repeat(200) {
                val rig = Rig()
                val route = rig.listen()
                route.partial(case.partial)
                val barrier = CyclicBarrier(2)
                val muter = Thread { barrier.await(); rig.mute(true) }.apply { start() }
                barrier.await()
                route.result(case.partial)
                muter.join(5000)
                assertTrue(rig.finals.size <= 1)
                assertNull(rig.cycles.draft)
                assertFalse(route.live)
                assertFalse(route.result(case.partial))
                assertTrue(rig.finals.size <= 1)
            }
        }
    }
}
