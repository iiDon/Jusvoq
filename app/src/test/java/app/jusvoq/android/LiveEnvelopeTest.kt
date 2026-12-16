package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class LiveEnvelopeTest {
    private val first = """{"id":"a","name":"screen"}"""
    private val next = """{"id":"b","name":"act","args":{"lines":["press home"]}}"""
    private fun batch(calls: String, extra: String = "") =
        """{"toolCall":{"functionCalls":[$calls]}$extra}"""

    @Test fun validBatchPreservesOrderAndOptionalArguments() {
        val calls = LiveProtocol.parse(batch("$first,$next")).calls
        assertEquals(listOf("a", "b"), calls.map { it.id })
        assertEquals(0, calls.first().args.length())
        assertEquals("press home", calls.last().args.getJSONArray("lines").getString(0))
    }

    @Test fun malformedSiblingInvalidatesTheWholeBatch() {
        for (bad in listOf(
            first, "false", """{"name":"end_call"}""", """{"name":"act","id":2}""",
            """{"id":" ","name":"end_call"}""", """{"id":"b","name":true}""",
            """{"id":"b","name":"act","args":[]}""",
        )) assertTrue(LiveProtocol.parse(batch("$first,$bad")).calls.isEmpty())
    }

    @Test fun controlSignalsRemainEffectiveWithoutStartingNewActions() {
        val interrupted = LiveProtocol.parse(batch(next, ""","serverContent":{"interrupted":true}"""))
        assertTrue(interrupted.interrupted)
        assertTrue(interrupted.calls.isEmpty())
        val failed = LiveProtocol.parse(batch(next, ""","error":{"status":"UNAVAILABLE"}"""))
        assertEquals("UNAVAILABLE", failed.error)
        assertTrue(failed.calls.isEmpty())
        val cancelled = LiveProtocol.parse(batch(next, ""","toolCallCancellation":{"ids":[1,"b",null," "]}"""))
        assertEquals(listOf("b"), cancelled.cancelled)
        assertTrue(cancelled.calls.isEmpty())
        val closing = LiveProtocol.parse(batch(next, ""","goAway":{}"""))
        assertTrue(closing.goAway)
        assertTrue(closing.calls.isEmpty())
    }

    @Test fun trailingPayloadCannotReleaseAnAction() {
        assertThrows(ActionFailed::class.java) {
            LiveProtocol.parse(batch(next) + """{"error":{"code":429}}""")
        }
    }
}
