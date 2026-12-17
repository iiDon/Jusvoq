package app.jusvoq.android

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** One entry of the conversation, as the API wants it, and which model wrote it. */
class Turn(val content: JSONObject, val model: String?, val observation: String? = null)

/**
 * The call without a voice: the user talks, a stronger text model hears the recording itself, works, and writes back.
 * The conversation is kept here word for word. Only old screens are thrown away, so it does not forget what was said.
 */
internal class Chat(
    private val scope: CoroutineScope,
    private val brain: ChatModel,
    private val agent: ChatHands,
    private val memory: ChatMemory,
    private val prefs: ChatSettings,
    private val speak: (String) -> Unit,
    private val trace: (String) -> Unit,
    private val pendingEnd: PendingEnd,
    private val hangUp: (PendingEnd.Ticket) -> Unit,
) {
    private class Said(
        val parts: JSONArray,
        val text: Deferred<String>,
        val command: ScrollContext.Attempt? = null,
        val speech: SpeechDraft.Final? = null,
    )

    private val readOnly = agent.readOnly
    private val scrolls = ScrollContext(android.os.SystemClock::elapsedRealtime) {
        runCatching { PhoneControl.instance?.scrollWindow() }.getOrNull()
    }
    private val waiting = ArrayDeque<Said>()
    private val log = ArrayList<Line>() // this call so far
    private var work: Job? = null

    val busy get() = work?.isActive == true

    private fun words(t: String) = JSONObject().put("text", t)

    @Synchronized
    fun hear(pcm: ByteArray) {
        pendingEnd.invalidate()
        LaunchWatch.cancelCurrent()
        scrolls.clear()
        val sound = Base64.encodeToString(Ears.wav(pcm), Base64.NO_WRAP)
        val part = JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", sound))
        add(Said(JSONArray().put(part), scope.async {
            val t = try { brain.transcribe(sound) } catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
            show(t)
            t
        }))
    }

    fun ask(text: String) = accept(SpeechDraft.Prepared(text), null)

    internal fun ask(final: SpeechDraft.Final) = accept(final.request, final)

    @Synchronized
    private fun accept(request: SpeechDraft.Prepared, speech: SpeechDraft.Final?) {
        pendingEnd.invalidate()
        // New input is a correction: never answer a prompt for the superseded request.
        LaunchWatch.cancelCurrent()
        val text = request.text
        show(text)
        if (request.stop) {
            stop()
            agent.stop()
            return
        }
        if (!readOnly && request.unfinished) {
            // A trailing pause supersedes the queued command without authorizing a new action.
            stop()
            clarify(interrupted = false)
            return
        }
        val command = if (readOnly) null else scrolls.begin(request, prefs.guide, busy)
        if (!readOnly && command == null && request.repeat) {
            clarify(busy)
            return
        }
        add(Said(JSONArray().put(words(text)), scope.async { text }, command, speech))
    }

    private fun clarify(interrupted: Boolean) {
        if (!Call.active) return
        val reply = QuickRequest.clarification(prefs.english, prefs.quiet, prefs.silent, interrupted) ?: return
        if (reply.speak) speak(reply.text)
        Call.endLine()
        Call.transcript(false, reply.text)
        Call.endLine()
    }

    private fun show(t: String) {
        trace("heard: $t")
        if (t.isBlank()) return
        Call.endLine()
        Call.transcript(true, t)
        Call.endLine()
    }

    /** Something said during the work joins the next step, so the user can correct it on the way. */
    @Synchronized
    private fun add(s: Said) {
        waiting.addLast(s)
        if (!busy) work = scope.launch { answer() }
    }

    @Synchronized
    private fun next(): Said? = waiting.removeFirstOrNull()

    @Synchronized
    private fun corrected() = waiting.isNotEmpty()

    /** True when nothing new was said and the work may end. Same lock as [add], so no sentence falls between. */
    @Synchronized
    private fun rest(): Boolean = waiting.isEmpty().also { if (it) work = null }

    @Synchronized
    fun stop() {
        pendingEnd.invalidate()
        LaunchWatch.cancelCurrent()
        scrolls.clear()
        waiting.clear()
        work?.cancel()
        work = null
    }

    private fun phase(from: Phase, to: Phase) = Call.update { if (it.phase == from) it.copy(phase = to) else it }

    private suspend fun answer() {
        do {
            val heard = ArrayList<Said>()
            val done = ArrayList<String>()
            val guard = agent.readOnlyGuard()
            var reply = ""
            try {
                phase(Phase.Listening, Phase.Acting)
                reply = turn(heard, done, guard)
            } catch (e: CancellationException) {
                done += "stopped by the user before it was finished"
                throw e
            } catch (e: ActionFailed) {
                reply = if (prefs.english) "Could not finish: ${e.message}" else "ما قدرت أكمل: ${e.message}"
            } catch (e: Exception) {
                reply = if (prefs.english) "Request failed. Check the provider settings." else "صار خطأ: ${e.javaClass.simpleName}"
            } finally {
                phase(Phase.Acting, Phase.Listening)
                withContext(NonCancellable) { keep(heard, done, reply, guard) }
            }
        } while (!rest())
    }

    /** One request from start to end: think, act, look, until the model writes its answer. */
    private suspend fun turn(heard: MutableList<Said>, done: MutableList<String>, guard: ReadOnlyTurn?): String {
        fun dispatch() {
            if (BuildConfig.DEBUG) heard.lastOrNull()?.speech?.firstDispatch { ms, reused ->
                android.util.Log.d("Jusvoq", "Speech final to first tool: ${ms}ms, prepared=$reused")
            }
        }
        val now = ArrayList<Turn>()
        fun listen(parts: JSONArray) {
            while (true) {
                val s = next() ?: break
                // A queued correction supersedes a repeat. Never pass the fragment to the model.
                if (s.command?.repeat == true && (heard.isNotEmpty() || corrected())) continue
                heard += s
                for (i in 0 until s.parts.length()) parts.put(s.parts.get(i))
            }
        }
        val first = JSONArray()
        listen(first)
        heard.singleOrNull()?.command?.let { attempt ->
            if (attempt.repeat && !scrolls.valid(attempt, prefs.guide)) {
                clarify(corrected())
                return SILENT
            }
            val line = attempt.line
            val result = agent.shortcut(attempt) {
                // Recheck after acquiring the action lock. A correction can arrive while queued.
                if (corrected() || !scrolls.valid(attempt, prefs.guide)) throw ActionFailed("Shortcut expired")
                dispatch()
            }
            val ok = result.optBoolean("ok")
            val receipt = result.optJSONArray("done")?.optString(0)
            scrolls.finish(attempt, ok && !prefs.guide && attempt.verified(receipt))
            done += "$line: " + when {
                !ok -> "blocked or unverified"
                line.startsWith("settings ") -> "requested, destination unverified"
                else -> "performed"
            }
            if (ok || corrected()) return SILENT
            return SettingsNavigation.failureReply(line, result.optString("error"), prefs.english)
                ?: if (prefs.english) "I couldn't verify that step."
                else "ما قدرت أتأكد من تنفيذ الخطوة."
        }
        now += Turn(JSONObject().put("role", "user").put("parts", first), null,
            "[the screen now]\n" + agent.seen())
        val system = agent.systemPrompt(text = true)
        val tools = agent.tools(text = true)
        val toolScope = ToolScope(tools)
        val before = if (readOnly) emptyList() else history()
        // One user request. A call that already ran here never runs again, even if a gateway sends it back.
        val completed = CompletedCalls()
        for (step in 1..40) {
            val revision = pendingEnd.snapshot()
            // A private session never shares a picture, whatever the hands would offer.
            val out = brain.chat(system, before + now, tools, if (readOnly) null else agent.picture(), guard)
            guard?.requireCurrent()
            // A correction during inference supersedes every pending tool, including hang-up.
            if (corrected()) {
                val updated = JSONArray()
                listen(updated)
                now += Turn(JSONObject().put("role", "user").put("parts", updated), null,
                    "[updated request, use the current screen]\n" + agent.seen())
                continue
            }
            now += out
            val parts = out.content.optJSONArray("parts") ?: JSONArray()
            val all = (0 until parts.length()).map(parts::getJSONObject)
            val calls = all.mapNotNull { it.optJSONObject("functionCall") }
            val text = all.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
            val back = JSONArray()
            val accepted = toolScope.accepts(calls)
            if (accepted && calls.singleOrNull()?.optString("name") == "end_call") {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                pendingEnd.schedule(revision, null, guard)?.let(hangUp)
                return text
            }
            for ((index, c) in calls.withIndex()) {
                val call = ToolCall(c.optString("id"), c.optString("name"), c.optJSONObject("args") ?: JSONObject())
                val result = if (!accepted) {
                    JSONObject().put("ok", false).put("error",
                        "No tools ran. Use only the offered tools and request end_call separately.")
                } else if (index == 0 && !corrected()) {
                    if (completed.has(call)) CompletedCalls.refusal() else {
                        dispatch()
                        kotlinx.coroutines.withContext(ChatInputGuard(::corrected)) { agent.run(call) }
                            .also { completed.add(call) }
                    }
                } else JSONObject().put("ok", false).put("error", "Not executed. Review the latest request and screen before choosing another step.")
                trace("${call.name} ${call.args} -> ${result.toString().take(500)}")
                done += "${call.name} ${call.args.toString().take(120)}: ${result.optString("error").ifEmpty { result.optJSONArray("done")?.join(", ") ?: result.optString("element", "ok") }.take(160)}"
                val r = JSONObject().put("name", call.name).put("response", result)
                if (call.id.isNotEmpty()) r.put("id", call.id)
                back.put(JSONObject().put("functionResponse", r))
            }
            listen(back)
            if (back.length() == 0) {
                if (text.isNotEmpty() || step >= 3) return text
                back.put(words("[no answer arrived: continue, or write your reply]"))
            }
            now += Turn(JSONObject().put("role", "user").put("parts", back), null)
        }
        return if (prefs.english) "Stopped after 40 steps" else "وقفت بعد 40 خطوة وما اكتملت المهمة"
    }

    private fun history(): List<Turn> = synchronized(log) {
        log.takeLast(80).map {
            Turn(JSONObject().put("role", if (it.fromUser) "user" else "model").put("parts", JSONArray().put(words(it.text))), null)
        }
    }

    private suspend fun keep(heard: List<Said>, done: List<String>, reply: String, guard: ReadOnlyTurn?) {
        val said = heard.mapNotNull { s -> runCatching { withTimeoutOrNull(4000) { s.text.await() } }.getOrNull() }
            .filter { it.isNotBlank() }.joinToString(" ")
        // Waiting for a transcription can outlive the protected window.
        if (guard?.valid() == false) return
        val silent = reply.isBlank() || SILENT in reply
        if (silent && (said.isEmpty() || done.isEmpty())) return
        val did = if (done.isEmpty()) "" else "(what you did: " + done.takeLast(12).joinToString("; ") + ") "
        val mine = if (silent) "" else reply
        if (!readOnly) synchronized(log) { log += listOf(Line(true, said.ifEmpty { "(not clear)" }), Line(false, did + mine)) }
        if (!readOnly) memory.add(listOf(Line(true, said), Line(false, mine.ifEmpty { "(stopped)" })))
        if (silent || (!readOnly && prefs.silent) || !Call.active) return
        if (!prefs.quiet && !prefs.silent) speak(Call.plain(reply))
        trace("said: $reply")
        Call.endLine()
        Call.transcript(false, reply)
        Call.endLine()
        if (!readOnly && prefs.drawing && prefs.quiet && (reply.length > 110 || '\n' in reply)) runCatching { agent.write(reply) }
    }

    private companion object { const val SILENT = "[silent]" }
}
