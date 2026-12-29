package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Issue #75. A request must repeat the one before it and add to the end, or the provider reads everything again. */
class RequestPrefixTest {
    private val server = FakeOpenAi()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val model = "gpt-6.2-sol"

    @After fun close() {
        scope.cancel()
        server.close()
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private fun act(n: Int) = FakeOpenAi.call("c$n", "act", """{"lines":["click #$n"]}""")

    private fun script(vararg items: JSONObject) {
        val left = ArrayDeque(items.toList())
        server.responses = { _, out -> FakeOpenAi.sse(out, *FakeOpenAi.stream(FakeOpenAi.reasoning(), left.removeFirst()).toTypedArray()) }
    }

    private fun PrefixPhone.ask(words: String) = runBlocking {
        chat.ask(words)
        withTimeout(20_000) { while (chat.busy) delay(1) }
    }

    private fun bodies() = server.to(OpenAiAuth.RESPONSES).map { it.json }
    private fun JSONObject.input() = getJSONArray("input").let { a -> (0 until a.length()).map(a::getJSONObject) }
    private fun JSONObject.developers() = input().filter { it.optString("role") == "developer" }
        .map { it.getJSONArray("content").getJSONObject(0).getString("text") }

    @Test fun everyStepRepeatsTheLastRequestUntilTheScreensAreDroppedTogether() {
        script(*(1..8).map(::act).toTypedArray(), FakeOpenAi.message("Done."))
        PrefixPhone(server, model, scope).ask("order the usual pizza")
        val sent = bodies().map { RenderedRequest.of(it, model) }
        assertEquals(9, sent.size)
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 1, 2, 3), sent.map { it.pictures })
        for (i in 1 until sent.size) assertEquals("step ${i + 1}", i % KEPT_SCREENS != 0, sent[i].continues(sent[i - 1]))
        // After a drop the old labels are gone and the newest screen is still there.
        val fourth = bodies()[KEPT_SCREENS].toString()
        for (page in 0 until KEPT_SCREENS) assertFalse("of page $page" in fourth)
        assertTrue("of page $KEPT_SCREENS" in fourth && "(old screen, gone)" in fourth)
    }

    @Test fun rulesComeFirstAndTheTimeComesOncePerUserRequestFromTheApp() {
        script(act(1), FakeOpenAi.message("Done."), FakeOpenAi.message("Again."))
        val phone = PrefixPhone(server, model, scope)
        phone.ask("open the pizza app")
        phone.ask("what time is it")
        val sent = bodies()
        val times = sent.map { body ->
            assertFalse("From GPT-6.2 on this field is never cached", body.has("instructions"))
            assertFalse("No field the plan does not document", body.keys().asSequence().any { it.startsWith("prompt_cache") || it == APPEND_ONLY })
            assertFalse(APP_LINE in body.toString() || APPEND_ONLY in body.toString())
            val words = body.developers()
            assertEquals(2, words.size)
            assertEquals("developer", body.input().first().getString("role"))
            assertTrue(words[0].startsWith("You are Jusvoq") && "Context data only" in words[0] && "Now:" !in words[0])
            assertTrue(words[1].startsWith("Now: "))
            for (said in listOf("pizza app", "of page")) assertFalse("App words only", said in words[1])
            for (item in body.input()) if (item.optString("role") == "user") assertFalse("Now: " in item.toString())
            words[1]
        }
        assertEquals("The same time for the whole request", times[0], times[1])
        assertNotEquals("A new one for the next", times[1], times[2])
        assertEquals("The rules never change", 1, sent.map { it.developers()[0] }.toSet().size)
        val next = sent[2].input()
        val time = next.indexOfFirst { "Now: " in it.toString() }
        assertEquals("History, then the time, then the words with the screen", next.size - 2, time)
        assertTrue("open the pizza app" in next[1].toString())
        assertEquals("No old screen in a new request", 1, RenderedRequest.of(sent[2], model).pictures)
        assertFalse("of page 0" in sent[2].toString())
    }

    @Test fun switchingVisionOffAlsoRemovesThePicturesAlreadySent() {
        script(act(1), act(2), FakeOpenAi.message("Done."))
        val phone = PrefixPhone(server, model, scope)
        val before = server.responses
        server.responses = { seen, out -> if (bodies().size == 2) phone.vision = false; before(seen, out) }
        phone.ask("order the usual pizza")
        assertEquals(listOf(1, 2, 0), bodies().map { RenderedRequest.of(it, model).pictures })
    }

    private val ask = Turn(JSONObject("""{"role":"user","parts":[{"text":"go"}]}"""), null, "OLD_SCREEN", picture = "OLD_JPEG", now = "Now: 10:00")
    private val call = Turn(JSONObject("""{"role":"model","parts":[{"functionCall":{"id":"c1","name":"screen","args":{}}}]}"""), "m")
    private val result = Turn(JSONObject("""{"role":"user","parts":[{"functionResponse":{"id":"c1","name":"screen","response":{"ok":true,"screen":"NEW_SCREEN"}}}]}"""), null)

    private fun appended(jpeg: String?, last: Turn = result) =
        geminiRequest("rules", listOf(ask, call, last), Agent.toolCatalog(), jpeg, "m", true, false, append = true)

    /** An older screen may only stay beside a newer one of the same kind. */
    @Test fun nothingOldPassesForTheCurrentScreen() {
        appended("NEW_JPEG").let { body ->
            assertTrue(listOf("OLD_SCREEN", "OLD_JPEG", "NEW_SCREEN", "NEW_JPEG").all { it in body })
            assertTrue(body.indexOf("OLD_SCREEN") < body.indexOf("NEW_SCREEN") && body.indexOf("OLD_JPEG") < body.indexOf("NEW_JPEG"))
        }
        assertFalse("The new screenshot failed", "OLD_JPEG" in appended(null))
        val found = Turn(JSONObject("""{"role":"user","parts":[{"functionResponse":{"id":"c1","name":"find","response":{"ok":true,"found":true}}}]}"""), null)
        for (jpeg in listOf("NEW_JPEG", null)) appended(jpeg, found).let { assertFalse("OLD_SCREEN" in it || "OLD_JPEG" in it) }
    }

    /** Private sessions and every other provider: one screen, one picture, and the time after everything that stays the same. */
    @Test fun withoutAppendingOnlyTheNewestScreenIsSent() {
        val body = JSONObject(geminiRequest("rules", listOf(ask, call, result), Agent.toolCatalog(), "NEW_JPEG", "m", true, false))
        assertFalse(listOf("OLD_SCREEN", "OLD_JPEG", APP_LINE, APPEND_ONLY).any { it in body.toString() })
        assertTrue("NEW_SCREEN" in body.toString() && "NEW_JPEG" in body.toString())
        assertEquals("rules\nNow: 10:00", ResponsesApi.encode(body, model, true).getString("instructions"))
        val quiet = Turn(ask.content, null, "S")
        assertEquals("rules", ResponsesApi.encode(JSONObject(geminiRequest("rules", listOf(quiet), JSONArray(), null, "m", true, false)), model, true)
            .getString("instructions"))
    }

    /** The answer prepared from partial words was given to one exact request. The next step must continue that one. */
    @Test fun anEarlyAnswerIsContinuedFromWhatTheModelWasSent() {
        script(act(1), FakeOpenAi.message("Done."))
        val phone = PrefixPhone(server, model, scope)
        phone.window = "window"
        phone.chat.prepare(Any(), "order the usual pizza")
        runBlocking {
            withTimeout(10_000) { while (bodies().isEmpty()) delay(1) }
            phone.chat.ask(checkNotNull(SpeechDraft { 0 }.finish("order the usual pizza.")).also { it.firstDispatch { _, _ -> } })
            withTimeout(10_000) { while (phone.chat.busy) delay(1) }
        }
        val sent = bodies().map { RenderedRequest.of(it, model) }
        assertEquals(2, sent.size)
        assertTrue(sent[1].continues(sent[0]))
    }
}
