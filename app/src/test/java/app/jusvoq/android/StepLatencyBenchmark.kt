package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #75. SIMULATED time: the real [Chat], [EarlyCue] and [ScreenSettle] with a fake model and a fake phone on a
 * virtual clock. It compares code changes. It says nothing about the speed of a real phone, network or model.
 *
 * Where one request spends its time: the recognizer turns the last words into a final transcript ([FINAL]), the
 * elements are read ([READ]), the picture is taken and compressed ([SHOT]), the model answers ([THINK]), the step is
 * sent ([TAP]), the screen settles (0.25 to 1.8 s), and the next look starts the cycle again. The costs are guesses.
 */
class StepLatencyBenchmark {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private enum class Screen { QUIET, BUSY, SILENT }

    private class Case(val name: String, val words: String, val steps: Int, val screen: Screen = Screen.QUIET,
        val together: Boolean = true, val pauseAt: Long? = null, val moves: Boolean = false,
        val final: String = words)

    private val cases = listOf(
        Case("one step", "open the pizza app", 1),
        Case("4 steps, sent together", "fill in the form", 4),
        Case("4 steps, sent one by one", "fill in the form", 4, together = false),
        Case("3 steps, busy screen", "fill in the form", 3, Screen.BUSY, together = false),
        Case("3 steps, screen never reacts", "fill in the form", 3, Screen.SILENT, together = false),
        Case("pause inside the sentence", "open the pizza app", 1, pauseAt = -900),
        Case("screen changes while speaking", "open the pizza app", 1, moves = true),
        Case("last word corrected at the end", "open the pizza app", 1, final = "open the pasta app"),
        Case("local: go back", "go back", 1),
        Case("local: ارجع", "ارجع", 1),
    )

    private class Phone(val time: VirtualTime, val screen: Screen) : ChatHands {
        val ran = mutableListOf<Long>()
        var page = 0
        private var actedAt = -10_000L
        override val readOnly = false
        override fun readOnlyGuard(): ReadOnlyTurn? = null
        override fun systemPrompt(text: Boolean) = "rules"
        override fun tools(text: Boolean): JSONArray = Agent.toolCatalog()
        override suspend fun seen(): String { delay(READ); return "page $page after ${ran.size}" }
        override fun window(): Any? = page
        override suspend fun picture(): String? { delay(SHOT); return "jpeg" }
        private fun latest(): Long = when (screen) {
            Screen.QUIET -> minOf(time.now, actedAt + 120)
            Screen.BUSY -> time.now - time.now % 100
            Screen.SILENT -> actedAt - 1000
        }
        private suspend fun step() {
            delay(TAP)
            ran += time.now
            actedAt = time.now
            ScreenSettle.await({ time.now }, ::latest, time.now - 1, false, 250, 1800) { delay(PRINT); Print(1, listOf(ran.size)) }
        }
        override suspend fun run(call: ToolCall): JSONObject {
            val steps = currentCoroutineContext()[ReplySteps]
            if (steps?.last == false || !call.id.endsWith("-0")) delay(PRINT) // the check that a planned target is still there
            step()
            val out = JSONObject().put("ok", true).put("done", JSONArray().put("pressed"))
            return if (steps?.last == false) out else out.put("screen", seen())
        }
        override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject {
            beforeDispatch(); step()
            return JSONObject().put("ok", true).put("done", JSONArray().put("pressed"))
        }
        override suspend fun write(answer: String) {}
        override fun stop() {}
    }

    private class Model(val phone: Phone, val case: Case) : ChatModel {
        var asked = 0
        override suspend fun chat(system: String, turns: List<Turn>, tools: JSONArray, jpeg: String?, guard: ReadOnlyTurn?): Turn {
            asked++
            delay(THINK)
            val left = case.steps - phone.ran.size
            val parts = JSONArray()
            if (left <= 0) parts.put(JSONObject().put("text", "done"))
            else repeat(if (case.together) left else 1) { n ->
                parts.put(JSONObject().put("functionCall", JSONObject().put("id", "c$asked-$n").put("name", "act")
                    .put("args", JSONObject().put("lines", JSONArray().put("click #${phone.ran.size + n}")))))
            }
            return Turn(JSONObject().put("role", "model").put("parts", parts), "fake")
        }
        override suspend fun transcribe(wav: String) = ""
    }

    private fun measure(case: Case): String {
        val time = VirtualTime()
        val scope = CoroutineScope(SupervisorJob() + time)
        val phone = Phone(time, case.screen)
        val model = Model(phone, case)
        var end = 0L
        Call.access = SessionAccess()
        Call.update { CallState(phase = Phase.Listening, startedAt = 1) }
        val chat = Chat(scope, model, phone, ChatMemory { end = time.now }, object : ChatSettings {
            override val guide = false
            override val english = true
            override val quiet = false
            override val silent = false
            override val drawing = false
        }, {}, {}, PendingEnd(), { time.now }) {}
        val cue = EarlyCue(time::later, chat::prepare, chat::dropEarly)
        val cycle = Any()
        // The recognizer reports the words as they are heard, then takes a while to call them final.
        case.pauseAt?.let { at -> time.later(LAST_WORD + at) { cue.partial(cycle, case.words.substringBeforeLast(' ')) } }
        time.run(LAST_WORD)
        cue.partial(cycle, case.words)
        if (case.moves) time.later(500) { phone.page++ }
        time.later(FINAL) {
            val draft = SpeechDraft { time.now }
            // Spend the one-time dispatch report: it writes to the Android log, which a JVM does not have.
            chat.ask(checkNotNull(draft.finish(case.final)).also { it.firstDispatch { _, _ -> } })
            cue.discard()
        }
        time.run()
        scope.cancel()
        assertTrue(case.name, phone.ran.isNotEmpty() && phone.ran.all { it >= LAST_WORD + FINAL })
        return "%-32s first action %5d ms  finished %5d ms  model requests %d".format(case.name,
            (phone.ran.firstOrNull() ?: -1) - LAST_WORD, end - LAST_WORD, model.asked)
    }

    @Test fun report() = cases.forEach { println("BENCH " + measure(it)) }

    private companion object {
        const val LAST_WORD = 5000L
        const val FINAL = 800L
        const val READ = 60L
        const val SHOT = 250L
        const val TAP = 20L
        const val PRINT = 40L
        const val THINK = 1500L
    }
}
