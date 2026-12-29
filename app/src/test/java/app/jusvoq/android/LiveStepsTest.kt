package app.jusvoq.android

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveStepsTest {
    private class Rig(before: suspend () -> Unit = {}) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gates = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
        val answers = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
        val log = CopyOnWriteArrayList<String>()
        val now = AtomicInteger()
        val most = AtomicInteger()
        val steps = LiveSteps(scope, { call ->
            log += "run ${call.id}"
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            try { JSONObject().put("ok", gate(call.id).await()) } finally { now.decrementAndGet() }
        }, { _, _ -> before() })

        fun gate(id: String) = gates.computeIfAbsent(id) { CompletableDeferred() }
        fun answer(id: String) = answers.computeIfAbsent(id) { CompletableDeferred() }
        fun start(id: String, alone: Boolean = true, valid: (() -> Boolean)? = { true }) =
            steps.start(ToolCall(id, "act", JSONObject()), alone, { valid }) { log += "answer $id"; answer(id).complete(it) }
        suspend fun ran(id: String) = withTimeout(5000) { while ("run $id" !in log) delay(2) }
        suspend fun idle() = withTimeout(5000) { while (steps.busy) delay(2) }
    }

    private fun rig(before: suspend () -> Unit = {}, test: suspend Rig.() -> Unit) = runBlocking {
        val r = Rig(before)
        try { withTimeout(10_000) { r.test() } } finally { r.scope.cancel() }
    }

    private fun refused(r: JSONObject) = !r.getBoolean("ok") && r.getString("error").startsWith("not run")

    @Test fun waitingStepRunsAfterSuccessAndNeverTogether() = rig {
        assertTrue(start("a")); assertTrue(start("b"))
        ran("a")
        assertFalse("only one may wait", start("c"))
        assertTrue(refused(answer("c").await()))
        gate("a").complete(true); ran("b"); gate("b").complete(true)
        assertTrue(answer("b").await().getBoolean("ok"))
        idle()
        assertEquals(listOf("run a", "answer c", "answer a", "run b", "answer b"), log.toList())
        assertEquals(1, most.get())
    }

    @Test fun failureStaleScreenAndUncertainStepsAreRefused() = rig {
        start("a"); start("b"); gate("a").complete(false)
        assertTrue(refused(answer("b").await())); idle()
        start("c"); start("d", valid = { false }); gate("c").complete(true)
        assertTrue(refused(answer("d").await())); idle()
        start("e"); assertFalse(start("f", valid = null))
        assertTrue(refused(answer("f").await()))
        assertTrue(log.none { it in setOf("run b", "run d", "run f") })
    }

    @Test fun speechDropsOnlyTheWaitingStep() = rig {
        start("a"); start("b"); steps.dropWaiting()
        assertTrue(refused(answer("b").await()))
        gate("a").complete(true)
        assertTrue(answer("a").await().getBoolean("ok")); idle()
        assertFalse("run b" in log)
    }

    @Test fun stopEndsBothAndLeavesNothingBehind() = rig {
        repeat(200) { // also hits a stop before the job's first line
            start("a$it"); start("b$it"); steps.stop()
            assertEquals("stopped by the user", answer("a$it").await().getString("error"))
            assertTrue(refused(answer("b$it").await()))
            idle()
            assertFalse("run b$it" in log)
        }
    }

    @Test fun serverCancellationWantsNoAnswerAndReleasesTheNextStep() = rig {
        start("a"); start("b"); steps.cancel("b"); steps.cancel("a"); idle()
        assertFalse(answer("a").isCompleted || answer("b").isCompleted)
        start("c"); start("d"); steps.cancel("c")
        assertTrue(refused(answer("d").await())); idle()
        assertTrue(start("e")); ran("e")
    }

    @Test fun anInterruptedPictureKeepsTheResultOfAFinishedAction() {
        val drawing = CompletableDeferred<Unit>()
        rig({ drawing.complete(Unit); delay(60_000) }) {
            start("a"); gate("a").complete(true); drawing.await(); steps.stop()
            assertTrue(answer("a").await().getBoolean("ok"))
        }
    }

    @Test fun toolsWithoutHandsStillRunBesideAStep() = rig {
        start("a"); start("say", alone = false); ran("say"); ran("a")
        assertTrue(steps.owns("a") && steps.owns("say"))
    }

    private fun message(content: String) = LiveProtocol.parse("""{"serverContent":{$content}}""")

    @Test fun thinkingTurnEndsOnlyWhenIdle() {
        val turn = LiveTurn(thinking = true)
        assertFalse(turn.ends(message(""""turnComplete":true,"interactionStatus":"IN_PROGRESS"""")))
        turn.said("Checking.")
        assertTrue(turn.working)
        assertFalse("a status-free sentence in the middle", turn.ends(message(""""turnComplete":true""")))
        turn.said("Done.")
        assertTrue(turn.ends(message(""""interactionStatus":"IDLE"""")))
        assertFalse(turn.working)
        assertEquals("Done.", turn.takeAnswer())
        assertEquals("", turn.takeAnswer())
        turn.ends(message(""""interactionStatus":"IN_PROGRESS""""))
        assertTrue(turn.ends(message(""""interrupted":true""")))
        assertFalse(turn.working)
    }

    @Test fun missingOrUnknownStatusKeepsTheOldTurnEnd() {
        for (thinking in listOf(true, false)) {
            val turn = LiveTurn(thinking)
            assertFalse(turn.ends(message("")))
            assertTrue(turn.ends(message(""""turnComplete":true""")))
            assertTrue(turn.ends(message(""""turnComplete":true,"interactionStatus":"NEW"""")))
        }
        val quick = LiveTurn(thinking = false)
        assertTrue(quick.ends(message(""""turnComplete":true,"interactionStatus":"IN_PROGRESS"""")))
        assertFalse(quick.working)
    }

    @Test fun setupSendsOnlyWhatTheModeSupports() {
        fun setup(level: String) = JSONObject(LiveProtocol.setup(Prefs.DEFAULT_MODEL, "hi", Agent.toolCatalog(), level, null)).getJSONObject("setup")
        fun behaviors(s: JSONObject) = s.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
            .let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("behavior") }.toSet() }
        val quick = setup("MINIMAL")
        assertFalse(quick.getJSONObject("generationConfig").has("thinkingConfig"))
        assertEquals(setOf("BLOCKING"), behaviors(quick))
        assertEquals(0, quick.getJSONObject("sessionResumption").length())
        val deep = setup("MEDIUM")
        assertEquals("MEDIUM", deep.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertEquals(setOf("NON_BLOCKING"), behaviors(deep))
    }

    @Test fun onlyOldDefaultsOfABuiltInProfileMove() {
        val mine = listOf(Profile("mine", "Mine"))
        fun moved(model: String?, planner: String?, provider: String = "gemini", active: String = "everyday") =
            Prefs.oldDefaults(model, planner, provider, active, mine)
        assertEquals(listOf("model", "planner"), moved(Prefs.OLD_MODEL, Prefs.OLD_PLANNER))
        assertEquals(listOf("model"), moved(Prefs.OLD_MODEL, "my-planner"))
        assertEquals(listOf("planner"), moved("my-live", Prefs.OLD_PLANNER))
        assertTrue(moved(null, null).isEmpty())
        assertTrue(moved(Prefs.OLD_MODEL, Prefs.OLD_PLANNER, active = "mine").isEmpty())
        assertTrue("another provider's model", moved(null, Prefs.OLD_PLANNER, provider = "openai").isEmpty())
    }

    @Test fun pictureComesFirstOnlyWhenTextCannotNameTheButtons() {
        fun result(screen: String) = JSONObject().put("ok", true).put("screen", screen)
        assertFalse(needsPicture(result("app: x\n#1 button \"Wi-Fi\" (1 2)\n#2 list \"\" (1 2)\n")))
        assertTrue(needsPicture(result("app: x\n#1 button \"\" (1 2)\n")))
        assertTrue(needsPicture(result("app: x\n(no readable elements: use the picture and X Y)\n")))
        assertFalse(needsPicture(JSONObject().put("ok", true)))
    }

    /**
     * SIMULATED: a fake server with fixed delays, no Gemini. It sends the second step of each pair while the
     * first still runs, as a thinking model with NON_BLOCKING tools may, and asks again when it was refused.
     */
    private class Outcome(val ms: Long, val decisions: Int, val refusals: Int)

    private suspend fun simulate(mayWait: Boolean): Outcome {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val toServer = Channel<String>(Channel.UNLIMITED)
        val toApp = Channel<String>(Channel.UNLIMITED)
        val steps = LiveSteps(scope, { delay(TOOL_MS); JSONObject().put("ok", true) })
        scope.launch {
            for (raw in toApp) for (call in LiveProtocol.parse(raw).calls) {
                steps.start(call, alone = true, follow = { if (mayWait) ({ true }) else null }) { toServer.trySend(LiveProtocol.toolResult(call, it)) }
            }
        }
        var id = 0
        var decisions = 0
        var refusals = 0
        fun send() { toApp.trySend(JSONObject().put("toolCall", JSONObject().put("functionCalls", JSONArray().put(
            JSONObject().put("id", "s${++id}").put("name", "act")))).toString()) }
        suspend fun ok() = JSONObject(toServer.receive()).getJSONObject("toolResponse").getJSONArray("functionResponses")
            .getJSONObject(0).getJSONObject("response").getBoolean("ok")
        val start = System.nanoTime()
        repeat(PAIRS) {
            delay(DECIDE_MS); decisions++
            send(); delay(EARLY_MS); send()
            val missed = listOf(ok(), ok()).count { !it }
            refusals += missed
            repeat(missed) { delay(DECIDE_MS); decisions++; send(); assertTrue(ok()) }
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        scope.cancel()
        return Outcome(ms, decisions, refusals)
    }

    @Test fun simulatedWaitingStepSavesOneModelDecisionPerPair() = runBlocking {
        val before = async(Dispatchers.Default) { simulate(mayWait = false) }
        val after = async(Dispatchers.Default) { simulate(mayWait = true) }
        val (b, a) = before.await() to after.await()
        println("SIMULATED ${PAIRS * 2} steps, decision $DECIDE_MS ms, tool $TOOL_MS ms: " +
            "before ${b.ms} ms, ${b.decisions} decisions, ${b.refusals} refused; after ${a.ms} ms, ${a.decisions} decisions, ${a.refusals} refused")
        assertEquals(PAIRS * 2, b.decisions); assertEquals(PAIRS, b.refusals)
        assertEquals(PAIRS, a.decisions); assertEquals(0, a.refusals)
        assertTrue(a.ms < b.ms)
        val prompt = AssistantInstructions.build(AssistancePolicy(guide = false, drawing = true, silent = false, remember = false),
            AssistantInstructions.Channel.LIVE, english = true, quiet = true, vision = true)
        println("Setup without apps, memory and history: " + LiveProtocol.setup(Prefs.DEFAULT_MODEL, prompt, Agent.toolCatalog(), "MINIMAL", null).length + " characters")
    }

    private companion object {
        const val PAIRS = 3
        const val DECIDE_MS = 600L
        const val TOOL_MS = 500L
        const val EARLY_MS = 50L
    }
}
