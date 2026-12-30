package app.jusvoq.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Issue #75. The same task over HTTP and over one WebSocket: bytes sent, and local time from the end of one step until
 * the server has read the next request. The real chat, request builder and HTTP client talk to a fake server on this
 * computer, without encryption. Provider time, a phone's processor and its network are not measured.
 */
class PlanSocketBenchmark {
    @Before @After fun reset() {
        Call.access = SessionAccess()
        Call.update { CallState() }
    }

    private class Step(val bytes: Int, val ms: Double)

    @Test fun report() {
        for (drawn in listOf(false, true)) {
            val runs = (1..15).map { run(false, drawn) to run(true, drawn) }.drop(5)
            fun ms(i: Int, pick: (Pair<List<Step>, List<Step>>) -> List<Step>) = runs.map { pick(it)[i].ms }.sorted()[runs.size / 2]
            for (i in 0 until STEPS) println("SOCKET %s step %d: HTTP %d bytes %.1f ms, WebSocket %d bytes %.1f ms".format(
                if (drawn) "with pictures" else "text only", i + 1, runs[0].first[i].bytes, ms(i) { it.first }, runs[0].second[i].bytes, ms(i) { it.second }))
        }
    }

    private fun run(over: Boolean, drawn: Boolean): List<Step> = FakeOpenAi().use { server ->
        val steps = ArrayList<Pair<Int, Long>>()
        fun reply() = steps.size.let { n -> FakeOpenAi.stream("r$n", FakeOpenAi.reasoning(),
            if (n < STEPS) FakeOpenAi.call("c$n", "act", """{"lines":["click #${n * 3}"]}""") else FakeOpenAi.message("Done.")).toTypedArray() }
        server.responses = { seen, out -> steps += seen.body.toByteArray().size to System.nanoTime(); FakeOpenAi.sse(out, *reply()) }
        server.socket = { peer -> while (peer.next() != null) { steps += peer.bytes to System.nanoTime(); peer.send(*reply()) } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val phone = PrefixPhone(server, "gpt-6.1-terra", scope).also { it.drawn = drawn }
        try {
            if (over) phone.socket = PlanSocket(server.client, object : PlanTokens {
                override suspend fun access(stale: String?) = "T"
                override fun report(problem: PlanProblem?, detail: String) = Unit
            }, scope, SocketRoute(), { System.nanoTime() / 1_000_000 }).also { it.open() }
            runBlocking {
                withTimeout(20_000) { while (over && !phone.socket!!.isOpen) delay(1) }
                phone.readyAt += System.nanoTime()
                phone.chat.ask("open the pizza app and order the usual")
                withTimeout(20_000) { while (phone.chat.busy) delay(1) }
            }
        } finally { scope.cancel() }
        check(steps.size == STEPS && server.seen.isEmpty() == over)
        steps.mapIndexed { i, (bytes, at) -> Step(bytes, (at - phone.readyAt[i]) / 1e6) }
    }

    private companion object { const val STEPS = 6 }
}
