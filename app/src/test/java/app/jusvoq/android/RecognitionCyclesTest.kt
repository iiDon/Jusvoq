package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class RecognitionCyclesTest {
    // Model a recognizer that forwards queued callbacks to its latest listener.
    private class Input {
        lateinit var listener: SpeechDraft
        var destroyed = false
    }

    private val inputs = mutableListOf<Input>()
    private var meter = 0f
    private val cycles = RecognitionCycles(
        create = { Input().also { inputs.add(it) } },
        destroy = {
            check(!it.destroyed)
            it.destroyed = true
        },
        now = { 0L },
        onInputEnded = { meter = 0f },
    )

    private fun listen(): Input {
        cycles.start { device, cycle -> device.listener = cycle }
        return inputs.last()
    }

    @Test fun terminalCallbackClearsOnlyItsOwnMeterWithoutEndOfSpeech() {
        val first = listen().listener
        meter = .7f
        assertTrue(cycles.complete(first))
        assertEquals(0f, meter, 0f)
        val current = listen().listener
        meter = .9f
        assertFalse(cycles.complete(first))
        assertEquals(.9f, meter, 0f)
        cycles.interrupt()
        assertEquals(0f, meter, 0f)
        assertFalse(cycles.complete(current))
    }

    @Test fun lateCallbacksAfterRapidMuteAndResumeCannotFinishTheNewRequest() {
        val old = listen()
        old.listener.partial("open settings")
        cycles.interrupt()
        assertTrue(old.destroyed)
        val fresh = listen()
        assertNotSame(old, fresh)
        fresh.listener.partial("مرر فوق")
        old.listener.partial("stop")
        assertFalse(cycles.complete(old.listener))
        assertNull(old.listener.finish("open settings"))
        assertSame(fresh.listener, cycles.draft)
        assertTrue(cycles.complete(fresh.listener))
        val final = checkNotNull(fresh.listener.finish("مرر فوق"))
        assertTrue(final.reused)
        assertEquals("scroll up", final.request.command)
    }

    @Test fun normalCompletionReusesInputAndDuplicateRestartsDoNotReplaceTheCurrentDraft() {
        val input = listen()
        val first = input.listener
        cycles.start { _, _ -> fail("duplicate restart") }
        assertTrue(cycles.complete(first))
        assertSame(input, listen())
        assertNotSame(first, input.listener)
        assertFalse(cycles.complete(first))
        assertTrue(cycles.complete(input.listener))
        assertEquals(1, inputs.size)
        assertFalse(input.destroyed)
        cycles.interrupt()
        cycles.interrupt()
        assertTrue(input.destroyed)
    }

    @Test fun cancellationInvalidatesTheDraftBeforeDestroyCanDeliverAnError() {
        lateinit var owner: RecognitionCycles<Input>
        owner = RecognitionCycles(
            create = { Input() },
            destroy = {
                assertFalse(owner.complete(it.listener))
                assertNull(it.listener.finish("stop"))
            },
            now = { 0L },
        )
        owner.start { input, draft -> input.listener = draft }
        owner.interrupt()
        assertNull(owner.draft)
    }
}
