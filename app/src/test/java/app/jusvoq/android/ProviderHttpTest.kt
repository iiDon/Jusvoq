package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProviderHttpTest {
    private val adapters = listOf(
        PlannerProvider("openai", "https://api.openai.com/v1", "fixture", false),
        PlannerProvider("openai", "https://api.moonshot.ai/v1", "fixture", false),
        PlannerProvider("openai", "https://fixture.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1", "fixture", false),
        PlannerProvider("openai", "https://fixture.invalid/v1", "fixture", false),
        PlannerProvider("anthropic", "https://api.anthropic.com/v1", "fixture", false),
    )
    private val payload = JSONObject("""{"systemInstruction":{"parts":[{"text":"rules"}]},"contents":[]}""")

    // Application interceptor always returns locally, before DNS or network I/O.
    private fun fixture(status: Int, attempts: AtomicInteger, body: (Call) -> ResponseBody) =
        OkHttpClient.Builder().addInterceptor { chain ->
            attempts.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture")
                .header("Location", "https://other.invalid/")
                .body(body(chain.call())).build()
        }.build()

    @Test fun quotaAndRedirectsFailOnceWithoutExposingBodyOrFollowingLocation() {
        for (status in listOf(429, 307, 503)) {
            val attempts = AtomicInteger()
            val http = fixture(status, attempts) { "private diagnostic".toResponseBody() }
            for (adapter in adapters) {
                val error = assertThrows(ActionFailed::class.java) {
                    runBlocking { adapter.exchange(http, payload, "fixture") }
                }
                assertEquals("Provider HTTP $status", error.message)
            }
            assertEquals(adapters.size, attempts.get())
        }
    }

    @Test fun cancellationAbortsActiveCallAndDiscardsLateResponse() = runBlocking {
        for (adapter in adapters) {
            val attempts = AtomicInteger()
            val started = CompletableDeferred<Call>()
            val release = CountDownLatch(1)
            val closed = CompletableDeferred<Unit>()
            val http = fixture(200, attempts) { call ->
                val source = object : ForwardingSource(Buffer().writeUtf8("{}")) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        started.complete(call)
                        if (!release.await(5, TimeUnit.SECONDS)) throw IOException("fixture timeout")
                        return super.read(sink, byteCount)
                    }
                    override fun close() {
                        super.close()
                        closed.complete(Unit)
                    }
                }
                source.buffer().asResponseBody()
            }
            val job = launch {
                adapter.exchange(http, payload, "fixture")
                fail("Cancelled call returned a response")
            }
            try {
                val call = withTimeout(5000) { started.await() }
                job.cancelAndJoin()
                assertTrue(call.isCanceled())
            } finally {
                release.countDown()
            }
            withTimeout(5000) { closed.await() }
            assertEquals(1, attempts.get())
        }
    }

    @Test fun contradictoryToolCompletionFailsOnceOnEveryAdapter() {
        val request = JSONObject(payload.toString()).put("tools",
            org.json.JSONArray("""[{"functionDeclarations":[{"name":"act"}]}]"""))
        for (adapter in adapters) {
            val attempts = AtomicInteger()
            val http = fixture(200, attempts) { call ->
                val reply = if (call.request().url.host == "api.anthropic.com")
                    """{"stop_reason":"end_turn","content":[{"type":"tool_use","id":"a","name":"act","input":{}}]}"""
                else """{"choices":[{"finish_reason":"stop","message":{"tool_calls":[{"id":"a","function":{"name":"act","arguments":"{}"}}]}}]}"""
                reply.toResponseBody()
            }
            val error = assertThrows(ActionFailed::class.java) {
                runBlocking { adapter.exchange(http, request, "fixture") }
            }
            assertTrue(error.message.orEmpty().startsWith("Tool calls disagree"))
            assertEquals(1, attempts.get())
        }
    }

    @Test fun interruptedBodyCannotDeliverAnOtherwiseCompleteToolOrRetry() {
        val attempts = AtomicInteger()
        val http = fixture(200, attempts) { call ->
            val reply = if (call.request().url.host == "api.anthropic.com")
                """{"stop_reason":"tool_use","content":[{"type":"tool_use","id":"a","name":"act","input":{}}]}"""
            else """{"choices":[{"finish_reason":"tool_calls","message":{"tool_calls":[{"id":"a","function":{"name":"act","arguments":"{}"}}]}}]}"""
            object : ForwardingSource(Buffer().writeUtf8(reply)) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val n = super.read(sink, byteCount)
                    if (n == -1L) throw IOException("connection interrupted before EOF")
                    return n
                }
            }.buffer().asResponseBody()
        }
        for (adapter in adapters) {
            val error = assertThrows(ActionFailed::class.java) {
                runBlocking { adapter.exchange(http, payload, "fixture") }
            }
            assertEquals("Provider connection interrupted", error.message)
        }
        assertEquals(adapters.size, attempts.get())
    }
}
