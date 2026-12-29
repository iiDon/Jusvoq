package app.jusvoq.android

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Issue #10. SIMULATED: the real [PlannerLoop] with both real transports against local servers that wait the same time
 * before the first word and between lines. The delays are guesses, and the phone answers at once. It shows what the
 * code adds on each route. It says nothing about how fast Gemini or ChatGPT really is, or how many turns they need.
 */
class LongTaskBenchmark {
    private val replies = listOf(listOf("open \"Mail\"", "wait 100"), listOf("click #1", "wait 100"), listOf("done \"ok\""))

    private class Result(val first: Double, val total: Double)

    private suspend fun task(request: suspend (payload: String, onText: (String) -> Unit) -> Unit): Result {
        val from = System.nanoTime()
        fun ms() = (System.nanoTime() - from) / 1e6
        var first = 0.0
        PlannerLoop({ context, jpeg ->
            val payload = singleRequest("rules", context, jpeg, "low", json = false);
            { onText -> request(payload, onText) }
        }).run("task", { listOf("words") }, "Mail", look = { "#1 button Inbox" to "JPEG" }, run = { command, _ ->
            if (first == 0.0) first = ms()
            command.verb
        })
        return Result(first, ms())
    }

    private fun write(out: OutputStream, turn: Int, event: (String) -> JSONObject) {
        Thread.sleep(THINK)
        for (line in replies[turn % replies.size]) {
            out.write("data: ${event("$line\n")}\n\n".toByteArray())
            out.flush()
            Thread.sleep(LINE)
        }
    }

    private fun report(name: String, results: List<Result>, requests: Int) {
        fun median(of: (Result) -> Double) = results.map(of).sorted()[results.size / 2]
        println("BENCH SIMULATED %-8s delegate to first command %4.0f ms  whole task %5.0f ms  requests per task %.1f"
            .format(name, median { it.first }, median { it.total }, requests.toDouble() / results.size))
        assertEquals(replies.size * results.size, requests)
        // The first command never waits for the end of its reply.
        assertTrue(median { it.first } >= THINK)
    }

    @Test fun report() = runBlocking {
        val sse = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            val asked = AtomicInteger()
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: continue
                    thread(isDaemon = true) {
                        runCatching {
                            socket.use {
                                val input = it.getInputStream()
                                val head = StringBuilder()
                                while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                                input.readNBytes(Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt())
                                val out = it.getOutputStream()
                                out.write(sse)
                                fun event(text: String?) = JSONObject().put("candidates", JSONArray().put(JSONObject()
                                    .put("content", JSONObject().put("role", "model").put("parts", JSONArray().apply {
                                        if (text != null) put(JSONObject().put("text", text))
                                    })).apply { if (text == null) put("finishReason", "STOP") }))
                                write(out, asked.getAndIncrement(), ::event)
                                out.write("data: ${event(null)}\n\n".toByteArray())
                                out.flush()
                            }
                        }
                    }
                }
            }
            val http = OkHttpClient()
            val results = List(RUNS + 1) {
                task { payload, onText ->
                    geminiStream(http, "gemini-helium", "gemini-3.5-flash-lite", { Request.Builder()
                        .url("http://127.0.0.1:${server.localPort}/").post(payload.toRequestBody()).build() }, onText)
                }
            }
            // The first run pays for loading the classes.
            report("Gemini", results.drop(1), asked.get() - replies.size)
        }
        FakeOpenAi().use { openAi ->
            val asked = AtomicInteger()
            openAi.responses = { _, out ->
                val turn = asked.getAndIncrement()
                out.write(sse)
                out.write("data: ${FakeOpenAi.added(0, "message")}\n\n".toByteArray())
                write(out, turn) { FakeOpenAi.delta(0, it) }
                val message = FakeOpenAi.message(replies[turn % replies.size].joinToString("") { "$it\n" })
                FakeOpenAi.event(out, FakeOpenAi.done(0, message))
                FakeOpenAi.event(out, FakeOpenAi.completed(message))
            }
            val plan = ChatGptPlan(object : PlanTokens {
                override suspend fun access(stale: String?) = "TOKEN"
                override fun report(problem: PlanProblem?, detail: String) = Unit
            }, vision = true) { true }
            val results = List(RUNS + 1) {
                task { payload, onText -> plan.complete(openAi.client, JSONObject(payload), "gpt-6.1-terra", onText = onText) }
            }
            report("ChatGPT", results.drop(1), asked.get() - replies.size)
        }
    }

    private companion object {
        const val THINK = 600L
        const val LINE = 60L
        const val RUNS = 5
    }
}
