package app.jusvoq.android

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProviderParityTest {
    private val policy = AssistancePolicy(false, true, false, false)
    private val tools = policy.declarations(Agent.toolCatalog(), text = true, vision = false)
    private val input = Turn(JSONObject("""{"role":"user","parts":[{"text":"مرحبا"}]}"""), null)

    @Test fun chatAdaptersPreserveActionSchemaAndTextWithoutImages() {
        val body = JSONObject(geminiRequest("rules", listOf(input), tools, "fixture-image", "model", false, false))
        assertFalse(body.toString().contains("fixture-image"))
        val declarations = body.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val act = declarations.named("act").getJSONObject("parameters")
        assertEquals("lines", act.getJSONArray("required").getString(0))
        val endpoints = listOf(
            "https://api.openai.com/v1", "https://api.moonshot.ai/v1",
            "https://fixture.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1",
            "https://fixture.invalid/v1", "https://api.anthropic.com/v1",
        )
        for (base in endpoints) {
            val claude = base.contains("anthropic")
            val provider = PlannerProvider(if (claude) "anthropic" else "openai", base, "fixture", false)
            val payload = JSONObject(geminiRequest("rules", listOf(input), tools, "fixture-image", "model", true, false))
            val encoded = provider.encode(payload)
            assertTrue(encoded.toString().contains("مرحبا"))
            assertFalse(encoded.toString().contains("fixture-image"))
            val wire = encoded.getJSONArray("tools")
            val schema = if (claude) wire.named("act").getJSONObject("input_schema")
                else wire.named("act", true).getJSONObject("parameters")
            assertEquals(act.toString(), schema.toString())
            assertEquals(base + if (claude) "/messages" else "/chat/completions",
                provider.request(payload, "fixture").url.toString())
        }
    }

    private fun JSONArray.named(name: String, wrapped: Boolean = false) =
        (0 until length()).map { if (wrapped) getJSONObject(it).getJSONObject("function") else getJSONObject(it) }
            .single { it.getString("name") == name }

    @Test fun liveCarriesSchemaCancellationAndQuota() {
        val declarations = policy.declarations(Agent.toolCatalog(), text = false, vision = false)
        val setup = JSONObject(LiveProtocol.setup("fixture", "rules", declarations, "MINIMAL", null)).getJSONObject("setup")
        val act = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").named("act")
        assertEquals("BLOCKING", act.getString("behavior"))
        assertEquals("lines", act.getJSONObject("parameters").getJSONArray("required").getString(0))
        assertEquals(listOf("step"), LiveProtocol.parse("""{"toolCallCancellation":{"ids":["step"]}}""").cancelled)
        assertEquals("RESOURCE_EXHAUSTED", LiveProtocol.parse("""{"error":{"code":429,"status":"RESOURCE_EXHAUSTED"}}""").error)
    }

    @Test fun truncatedChatCannotExposeATool() {
        val reply = JSONObject("""{"candidates":[{"content":{"parts":[{"functionCall":{"name":"act"}}]}}]}""")
        val candidate = reply.getJSONArray("candidates").getJSONObject(0)
        assertThrows(ActionFailed::class.java) { geminiContent(reply) }
        candidate.put("finishReason", "MAX_TOKENS")
        assertThrows(ActionFailed::class.java) { geminiContent(reply) }
        candidate.put("finishReason", "STOP")
        assertNotNull(geminiContent(reply))
    }

    @Test fun bufferedGeminiToolCannotHideTrailingErrors() {
        val call = """{"functionCall":{"name":"end_call"}}"""
        val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[$call]}}]}"""
        assertNotNull(geminiContent("$body \r\n"))
        for (tail in listOf("""{"error":{"code":429}}""", "\u0000", "extra", "\n{")) {
            assertThrows(ActionFailed::class.java) { geminiContent(body + tail) }
        }
        assertThrows(ActionFailed::class.java) { geminiContent(body.dropLast(1)) }
    }

    @Test fun chatRejectsAmbiguousOrBlockedCallsBeforeDispatch() {
        val call = """{"functionCall":{"name":"end_call","args":{}}}"""
        val ok = """{"finishReason":"STOP","content":{"parts":[$call]}}"""
        fun reply(candidates: String) = JSONObject("""{"candidates":[$candidates]}""")
        assertNotNull(geminiContent(reply(ok)))
        for (invalid in listOf(
            reply("$ok,$ok"), reply(ok).put("error", JSONObject()),
            reply(ok).put("promptFeedback", JSONObject().put("blockReason", "SAFETY")),
            reply(ok).also { it.getJSONArray("candidates").getJSONObject(0).put("index", 1) },
            reply(ok.replace(call, """$call,{"thought":true,"functionCall":{"name":"end_call"}}""")),
            reply(ok.replace(call, """$call,{"functionCall":{"name":"act","args":[]}}""")),
            reply(ok.replace(call, """$call,{"functionResponse":{"name":"act","response":{}}}""")),
        )) assertThrows(ActionFailed::class.java) { geminiContent(invalid) }
    }

    @Test fun unfinishedCallInvalidatesAllChatPartsEvenWithStopReason() {
        val first = """{"functionCall":{"name":"screen"}}"""
        checkCallCompletion { fields ->
            val second = """{"functionCall":{"name":"act","args":{"lines":["press home"]},$fields}}"""
            val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[$first,$second]}}]}"""
            try {
                assertEquals(2, checkNotNull(geminiContent(body)).getJSONArray("parts").length())
                true
            } catch (_: ActionFailed) {
                false
            }
        }
    }

    @Test fun chatCallIdsAreOptionalButMustIdentifyOneCallWhenProvided() {
        fun reply(ids: String) = """{"candidates":[{"finishReason":"STOP","content":{"parts":[$ids]}}]}"""
        fun call(id: String) = """{"functionCall":{"name":"screen","id":$id}}"""
        val first = call("\"one\"")
        val second = call("\"two\"")
        assertNotNull(geminiContent(reply("$first,$second")))
        assertNotNull(geminiContent(reply("""$first,{"functionCall":{"name":"screen"}}""")))
        for (id in listOf("\"one\"", "\" \"", "null", "42", "{}")) {
            assertThrows(ActionFailed::class.java) { geminiContent(reply("$first," + call(id))) }
        }
    }

    @Test fun blockedFeedbackCannotJoinCommandFragmentsOrTriggerFallback() {
        val blocked = """data: {"promptFeedback":{"blockReason":"SAFETY"}}""" + "\n\n"
        val commands = PlannerLines { fragments += it }
        assertThrows(ActionFailed::class.java) {
            runBlocking { stream(200 to first + blocked + second + stop, emit = commands::append) }
        }
        assertTrue(fragments.isEmpty())
        assertEquals(listOf("/primary"), paths)
    }

    @Test fun geminiCannotUseUserContentAsAToolOrPlannerContinuation() {
        val body = """{"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[{"functionCall":{"name":"end_call","args":{}}}]}}]}"""
        assertNotNull(geminiContent(body))
        for (role in listOf("\"user\"", "\"system\"", "null", "42")) {
            assertThrows(ActionFailed::class.java) { geminiContent(body.replace("\"model\"", role)) }
        }
        val commands = PlannerLines { fragments += it }
        val wrong = second.replace("\"parts\":", "\"role\":\"user\",\"parts\":")
        assertThrows(ActionFailed::class.java) {
            runBlocking { stream(200 to first + wrong + stop, emit = commands::append) }
        }
        assertTrue(fragments.isEmpty())
        assertEquals(listOf("/primary"), paths)
    }

    @Test fun ratingMetadataDoesNotInterruptValidText() = runBlocking {
        val ratings = """data: {"promptFeedback":{"safetyRatings":[]}}""" + "\n\n"
        stream(200 to first + ratings + second + stop)
        assertEquals("scroll down\nمرحبا", fragments.joinToString(""))
    }

    private val paths = mutableListOf<String>()
    private val fragments = mutableListOf<String>()
    private val first = """data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"ignore"},{"text":"scroll "}]}}]}""" + "\r\n\r\n"
    private val second = """data: {"candidates":[{"content":{"parts":[{"text":"down\nمرحبا"}]}}]}""" + "\n\n"
    private val stop = """data: {"candidates":[{"finishReason":"STOP"}]}""" + "\n\n"

    private suspend fun stream(vararg replies: Pair<Int, String>, emit: (String) -> Unit = { fragments.add(it) }) {
        // Application interceptor terminates every call before DNS. Split even multi-byte characters.
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (status, data) = replies[paths.size]
            paths += request.url.encodedPath
            val source = object : ForwardingSource(Buffer().writeUtf8(data)) {
                override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(byteCount, 1L))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(source.buffer().asResponseBody()).build()
        }.build()
        geminiStream(http, "primary", "fallback", {
            Request.Builder().url("https://fixture.invalid/$it").build()
        }, emit)
    }

    @Test fun quotaBeforeOutputAllowsOneFallbackAcrossByteFragments() = runBlocking {
        stream(429 to "ignored", 200 to first + second + stop)
        assertEquals(listOf("/primary", "/fallback"), paths)
        assertEquals("scroll down\nمرحبا", fragments.joinToString(""))
    }

    @Test fun plannerLinesPreserveEverySplitAndEmitAtEachNewline() {
        val expected = listOf("", "scroll down\r", " ", "note \"مرحبًا 👋\"", "", "press home")
        val text = expected.joinToString("\n")
        // Include splits inside CRLF and between UTF-16 surrogate halves.
        for (split in 0..text.length) {
            val lines = mutableListOf<String>()
            val commands = PlannerLines { lines += it }
            val prefix = text.take(split)
            commands.append(prefix)
            commands.append("")
            assertEquals("split $split", expected.take(prefix.count { it == '\n' }), lines)
            commands.append(text.drop(split))
            assertEquals("split $split", expected.dropLast(1), lines)
            commands.finish()
            commands.finish()
            assertEquals("split $split", expected, lines)
        }
    }

    @Test fun plannerLinesHandleTinyFragmentsThenManyLinesInOneChunk() {
        val commands = PlannerLines { fragments += it }
        val longLine = "مرحبا".repeat(4096)
        for (ch in longLine) commands.append(ch.toString())
        assertTrue(fragments.isEmpty())
        val batch = List(2048) { "note \"$it\"" }
        commands.append(batch.joinToString("\n", prefix = "\n", postfix = "\n  \t"))
        assertEquals(listOf(longLine) + batch, fragments)
        commands.finish()
        assertEquals(listOf(longLine) + batch, fragments)
    }

    @Test fun plannerLinesStopImmediatelyWhenTheConsumerThrows() {
        val commands = PlannerLines {
            fragments += it
            if (it == "stop") throw ActionFailed("stopped")
        }
        commands.append("scroll ")
        assertThrows(ActionFailed::class.java) { commands.append("up\nstop\npress home\n") }
        assertEquals(listOf("scroll up", "stop"), fragments)
    }

    @Test fun inBandQuotaAfterACompletedLineNeverRestarts() {
        val quota = """data: {"error":{"code":429}}""" + "\n\n"
        val completed = mutableListOf<String>()
        val commands = PlannerLines { line ->
            val command = Lines.parse(line)
            completed += "${command.verb} ${command.text}"
        }
        assertThrows(ActionFailed::class.java) {
            runBlocking {
                stream(200 to first + second + quota, emit = commands::append)
                commands.finish()
            }
        }
        assertEquals(listOf("/primary"), paths)
        assertEquals(listOf("scroll down"), completed)
    }

    @Test fun terminalCandidateCanCarryTheLastPartOfACommand() = runBlocking {
        val last = """data: {"candidates":[{"content":{"role":"model","parts":[{"text":"down"}]},"index":0,"finishReason":"STOP"}]}""" + "\r\n\r\n"
        val commands = PlannerLines { fragments += it }
        stream(200 to first + last, emit = commands::append)
        commands.finish()
        assertEquals(listOf("scroll down"), fragments)
    }

    @Test fun truncatedTerminalEventCannotDispatchACompleteLookingCommand() {
        val last = """data: {"candidates":[{"content":{"parts":[{"text":"down\n"}]},"finishReason":"STOP"}]}"""
        val joinedError = "\ndata: {\"error\":{\"code\":429}}\n\n"
        for (suffix in listOf("", "\n", "\r\n", "\r\n\r", joinedError)) {
            paths.clear()
            val commands = PlannerLines { fragments += it }
            assertThrows(ActionFailed::class.java) {
                runBlocking {
                    stream(200 to first + last + suffix, emit = commands::append)
                    commands.finish()
                }
            }
            assertTrue(fragments.isEmpty())
            assertEquals(listOf("/primary"), paths)
        }
    }

    @Test fun multilineDataAndCommentsCommitOnlyOneEvent() = runBlocking {
        val split = first.replace("data: {", ": heartbeat\r\ndata: {\r\ndata: ")
        stream(200 to split + second + stop)
        assertEquals("scroll down\nمرحبا", fragments.joinToString(""))
    }

    @Test fun malformedSiblingCannotReleaseACommandFromTheSameEvent() {
        for (invalid in listOf(
            "null", "42", """{"text":false}""", """{"thought":"false","text":"press home\n"}""",
            """{"functionCall":{"name":"end_call"}}""",
            """{"functionResponse":null}""", """{"functionResponse":{"name":"act","response":{}}}""",
        )) {
            paths.clear()
            val last = """data: {"candidates":[{"content":{"parts":[{"text":"down\n"},$invalid]},"finishReason":"STOP"}]}""" + "\n\n"
            val commands = PlannerLines { fragments += it }
            assertThrows(ActionFailed::class.java) {
                runBlocking {
                    stream(200 to first + last, emit = commands::append)
                    commands.finish()
                }
            }
            assertTrue(fragments.isEmpty())
            assertEquals(listOf("/primary"), paths)
        }
    }

    @Test fun malformedOrSwitchedCandidatesNeverCompleteAPendingCommandOrRetry() {
        val suffix = """{"content":{"parts":[{"text":"down\n"}]}}"""
        for (candidates in listOf(
            "null", "{}", "[null]", "[42]", "[$suffix,null]", "[$suffix,$suffix]",
            """[{"index":1,"content":{"parts":[{"text":"down\n"}]}}]""",
            """[{"index":"0"}]""", """[{"index":null}]""",
            """[{"finishReason":"","content":{"parts":[{"text":"down\n"}]}}]""",
        )) {
            paths.clear()
            val invalid = """data: {"candidates":$candidates}""" + "\n\n"
            val commands = PlannerLines { fragments += it }
            assertThrows(ActionFailed::class.java) {
                runBlocking {
                    stream(200 to first + invalid + second + stop, 200 to first + second + stop,
                        emit = commands::append)
                    commands.finish()
                }
            }
            assertTrue(candidates, fragments.isEmpty())
            assertEquals(candidates, listOf("/primary"), paths)
        }
    }

    @Test fun truncatedPlannerReplyNeverRunsItsUnfinishedLine() {
        // "scroll down" was complete. The next line was cut, even where the last piece looks finished.
        for (text in listOf("", "home", "home\\n")) {
            paths.clear()
            fragments.clear()
            val cut = """data: {"candidates":[{"content":{"parts":[{"text":"$text"}]},"finishReason":"MAX_TOKENS"}]}""" + "\n\n"
            val commands = PlannerLines { fragments += it }
            assertThrows(ActionFailed::class.java) {
                runBlocking {
                    stream(200 to first + second.replace("مرحبا", "press ") + cut, 200 to first + second + stop, emit = commands::append)
                    commands.finish()
                }
            }
            assertEquals(listOf("scroll down"), fragments)
            assertEquals("no second attempt", listOf("/primary"), paths)
        }
    }

    @Test fun signaturesStayUnchangedForTheirOwnModelOnly() {
        val turn = Turn(JSONObject("""{"role":"model","parts":[{"thoughtSignature":"abc","functionCall":{"name":"act"}},{"functionCall":{"name":"screen"}}]}"""), "one")
        fun parts(model: String) = JSONObject(geminiRequest("rules", listOf(turn, input), tools, null, model, false, false))
            .getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("abc", parts("one").getJSONObject(0).getString("thoughtSignature"))
        assertEquals("skip_thought_signature_validator", parts("two").getJSONObject(0).getString("thoughtSignature"))
        assertFalse(parts("two").getJSONObject(1).has("thoughtSignature"))
    }

    @Test fun metadataBetweenFragmentsKeepsTheSameCandidate() = runBlocking {
        val metadata = """data: {"usageMetadata":{"totalTokenCount":7}}""" + "\n\n" +
            """data: {"candidates":[],"usageMetadata":{"totalTokenCount":8}}""" + "\n\n"
        val indexed = second.replace("""{"content":""", """{"index":0,"content":""")
        val commands = PlannerLines { fragments += it }
        stream(200 to first + metadata + indexed + stop, emit = commands::append)
        commands.finish()
        assertEquals(listOf("scroll down", "مرحبا"), fragments)
        assertEquals(listOf("/primary"), paths)
    }

    @Test fun incompleteTailDoesNotReturnSuccessfully() {
        assertThrows(ActionFailed::class.java) { runBlocking { stream(200 to first) } }
        assertEquals(listOf("/primary"), paths)
    }

    @Test fun cancellationStopsFurtherFragmentsAndFallback() = runBlocking {
        val job = launch {
            val context = currentCoroutineContext()
            stream(200 to first + second + stop) {
                fragments += it
                context[kotlinx.coroutines.Job]!!.cancel()
            }
        }
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
        assertEquals(listOf("scroll "), fragments)
        assertEquals(listOf("/primary"), paths)
    }
}
