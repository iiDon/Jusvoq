package app.jusvoq.android

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The live agent: the live model hears the user and watches the screen;
 * its tool calls become command lines that run through one safety gate.
 *
 *   voice + pictures -> live model -> act / find / check / say / draw / task
 *                                      |            |                  `- delegate -> planner loop
 *                                      |            `- fast judge
 *                                      `- PhoneControl (gate, then press, type, scroll)
 */
internal class Agent(
    private val context: Context,
    private val prefs: Prefs,
    private val brain: Brain,
    private val scope: CoroutineScope,
    private val memory: Memory,
    private val tellModel: (String) -> Unit,
    /** A delegated task finished, failed or was stopped. */
    private val taskEnded: () -> Unit = {},
) : ChatHands {
    private val access = Call.access
    override val readOnly = access.readOnly

    override fun readOnlyGuard(): ReadOnlyTurn? {
        if (!readOnly) return null
        return ReadOnlyTurn(access, { Call.access.takeIf { Call.active } }) {
            try {
                PhoneControl.instance?.takeIf { it.awake() }?.privateEpoch
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    override fun presence(): Any? = try {
        if (Call.active && Call.access === access) PhoneControl.instance?.awakeEpoch else null
    } catch (_: RuntimeException) {
        null
    }

    private class Task(val id: Int, val text: String, var state: String)

    private val hands = Mutex() // one thing at a time, like a person's finger
    private val tasks = ArrayList<Task>()
    private var planner: Job? = null
    private val guide get() = prefs.guide
    private val policy get() = AssistancePolicy(guide, prefs.drawing, prefs.silent, prefs.remember)

    val planning get() = planner?.isActive == true
    private val phone = PhoneTurn { planning }

    private val installedApps by lazy {
        val found = PhoneControl.instance?.launcherApps().orEmpty()
        appNames = AppNames(found)
        found.joinToString(", ") { it.first }
    }
    private fun apps() = installedApps

    /** Empty until [warm] or the first model request has read the apps. Until then the model opens them. */
    @Volatile override var appNames = AppNames.NONE
        private set

    override fun systemPrompt(text: Boolean): String = buildString {
        if (readOnly) {
            append(ReadOnlyTools.prompt(access, prefs.english))
            return@buildString
        }
        val channel = if (text) AssistantInstructions.Channel.CHAT else AssistantInstructions.Channel.LIVE
        appendLine(AssistantInstructions.build(policy, channel, prefs.english, prefs.quiet, visionEnabled,
            longTasks = !text && brain.plansOnChatGpt, webSearch = text && brain.searchesWeb,
            keepsScreens = text && brain.keepsScreens))
        val recent = if (text) emptyList() else Call.state.value.lines.takeLast(40)
        append(AssistantInstructions.context(
            now = if (text) null else now(),
            apps = if (guide) null else apps(),
            // A chat sends this call's own lines as its history, so they are not repeated here.
            memory = if (prefs.remember) memory.describe(thisCall = !text) else null,
            prior = if (recent.isEmpty()) null else Memory.script(recent),
        ))
    }

    override fun now() = if (readOnly) null else "Now: ${ZonedDateTime.now()}"

    override fun tools(text: Boolean) = if (readOnly) ReadOnlyTools.declarations(toolCatalog())
        else policy.declarations(toolCatalog(), text, visionEnabled)

    /** The screen for a model that asks nothing first; a missing one must not stop the conversation. */
    override suspend fun seen(): String = try { look() } catch (e: ActionFailed) { if (readOnly) "Screen unavailable" else e.message!! }

    /** A written answer too long for the caption line. */
    override suspend fun write(answer: String) {
        if (!readOnly && Call.active && prefs.drawing && !prefs.silent && !Lines.requestsSecret(answer)) {
            control().launchWatch.await()
            control().overlay.draw(Ink("answer", text = answer.take(4000)), emptyList())
        }
    }

    private val facts = DeviceFacts(context)

    override val player get() = if (readOnly || guide) null else sound
    private val sound by lazy { DeviceControls(context).player }

    override fun answer(question: PhoneQuestion, english: Boolean) =
        if (readOnly) null else InstantAnswer.say(question, facts, english)

    private val timings = if (BuildConfig.DEBUG) ToolTimings() else null

    override suspend fun run(call: ToolCall): JSONObject =
        timed({ it.optBoolean("ok") }) { dispatch(call) }

    /** Local navigation consumes only a receipt. Models always get fresh screen evidence. */
    override suspend fun shortcut(attempt: ScrollContext.Attempt, beforeDispatch: () -> Unit): JSONObject =
        timed({ it.optBoolean("ok") }) {
            kotlinx.coroutines.withContext(OwnWords) { actionBatch(listOf(attempt.line), screen = null) { execute(it, beforeDispatch) } }
        }

    private val phoneBook = DevicePhoneBook(context)

    override suspend fun reach(request: ContactRequest, beforeDispatch: () -> Unit): Boolean = timed({ it }) {
        if (readOnly || guide) return@timed false
        // Checked again before the action. A locked phone should not read the contacts either.
        if (control().isLocked()) throw ActionFailed(PhoneControl.LOCKED)
        val command = ContactLookup.command(request, phoneBook) ?: return@timed false
        execute(command, beforeDispatch)
        true
    }

    override val ways = if (readOnly) null else OwnWays(WayBook.of(context), { prefs.rememberWays && !guide && PhoneControl.instance?.isLocked() == false }, ::place,
        look = { PhoneControl.instance?.wayScreen() }, tell = { if (BuildConfig.DEBUG) android.util.Log.d("JusvoqWays", it) },
        hint = WaysHint({ !prefs.rememberWays && !prefs.rememberWaysHinted && !guide }) { prefs.rememberWaysHinted = true }) { beforeDispatch, run ->
        timed({ true }) {
            hands.withCurrentInput {
                if (guide) throw ActionFailed("Guide mode cannot act.")
                if (!Call.active || Call.access !== access) throw ActionFailed("Session ended")
                beforeDispatch()
                run(control().replayPhone(prefs.confirmRisky))
            }
        }
    }

    /** Null when the app is gone, so its ways do not fit any more. */
    private fun place(app: String): WayPlace? = try {
        WayPlace(context.packageManager.getPackageInfo(app, 0).longVersionCode, android.os.Build.FINGERPRINT,
            android.content.res.Resources.getSystem().configuration.locales.toLanguageTags() + if (prefs.english) "|en" else "|ar")
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }

    private suspend fun <T> timed(success: (T) -> Boolean, block: suspend () -> T): T {
        val window = timings ?: return block()
        StepTrace.mark("tool")
        try {
            return window.measure(success, block)
        } finally {
            StepTrace.mark("returned")
            android.util.Log.d("ToolTiming", window.summary().toString())
        }
    }

    private suspend fun dispatch(call: ToolCall): JSONObject = try {
        currentCoroutineContext().ensureActive()
        currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
        if (readOnly && !ReadOnlyTools.allowed(call.name)) throw ActionFailed("Read-only session. Explain the steps without executing.")
        if (PhoneControl.instance?.isLocked() == true) throw ActionFailed("The user must unlock the device first.")
        if (call.name in PhoneTurn.TOOLS) phone.live { tool(call) } else tool(call)
    } catch (e: TimeoutCancellationException) {
        failed("that took too long")
    } catch (e: CancellationException) {
        throw e
    } catch (e: ActionFailed) {
        failed(if (readOnly) "Read-only session. No action taken." else e.message!!)
    } catch (e: BadLine) {
        failed(e.message!!)
    } catch (e: Exception) {
        failed(e.javaClass.simpleName)
    }

    private suspend fun tool(call: ToolCall): JSONObject {
        val a = call.args
        return when (call.name) {
            "act" -> act(lines(a))
            "settings" -> {
                val page = a.optString("target").lowercase()
                if (page !in Lines.SETTINGS) failed("Unknown settings page")
                else act(listOf("settings $page"))
            }
            "draw" -> draw(lines(a))
            "screen" -> JSONObject().put("ok", true).put("screen", look())
            "find" -> {
                val steps = currentCoroutineContext()[ReplySteps]
                steps?.searching = true
                try {
                    find(a.optString("target"), a.optString("mark"), a.optString("label"), a.optString("list"), a.optBoolean("exact"))
                } finally { steps?.searching = false }
            }
            "check" -> check(a.optString("question"))
            "say" -> {
                showCaption(a.optString("text"))
                JSONObject().put("ok", true)
            }
            "remember" -> if (!prefs.remember) failed("Memory disabled") else {
                memory.remember(a.optString("text"))
                JSONObject().put("ok", true)
            }
            "forget" -> if (!prefs.remember) failed("Memory disabled") else JSONObject().put("ok", true).put("forgotten", memory.forget(a.optString("text")))
            "task" -> if (guide) failed("Tasks disabled in guide mode") else task(a.optString("op"), a.optString("text"))
            "find_contact" -> if (guide) failed("Contacts disabled in guide mode") else hands.withCurrentInput { contacts(a.optString("name")) }
            else -> failed("unknown tool ${call.name}")
        }
    }

    private fun showCaption(text: String) {
        if (!prefs.silent && !Lines.requestsSecret(text)) Call.update { it.copy(caption = text.take(300)) }
    }

    private fun failed(why: String) = JSONObject().put("ok", false).put("error", why)

    private fun control() =
        PhoneControl.instance ?: throw ActionFailed("phone control is off: ask the user to turn it on in Jusvoq")

    /** The screen as the model sees it. A page that is still nearly empty gets a moment to load first. */
    private suspend fun look(afterNavigation: Boolean = false, launchedSince: Long? = null): String {
        // A launch's own result may show its screen while the late-prompt watch finishes.
        // Every other read for a model waits for the watch first.
        PhoneControl.instance?.launchWatch?.let { if (launchedSince == null || it.generation == launchedSince) it.await() }
        if (readOnly) {
            if (!Call.active || Call.access !== access) throw ActionFailed("Session ended")
            val snapshot = control().reader.read(keep = false)
            return ReadOnlyTools.screen(access, Call.access, snapshot.app) {
                snapshot.elements.map { it.label }.filter { it.isNotBlank() }.joinToString("\n")
            }
        }
        val c = control()
        // A command receipt may arrive while Android still exposes the departing window.
        // Retry only the observation. A readable screen or explicit privacy refusal returns immediately.
        val end = SystemClock.uptimeMillis() + if (afterNavigation) 2400L else 480L
        while (true) {
            if (afterNavigation && (!Call.active || Call.access !== access)) throw ActionFailed("Session ended")
            val seen = c.changedAt
            val s = c.reader.read(keep = true, afterNavigation = afterNavigation)
            val remaining = end - SystemClock.uptimeMillis()
            if (s.readyForResponse(afterNavigation) || remaining <= 0) return s.describe()
            c.awaitChange(seen, minOf(120L, remaining))
        }
    }

    /** The model may send a list or one block of text. */
    private fun lines(a: JSONObject): List<String> {
        val list = a.optJSONArray("lines")
        val all = if (list != null) (0 until list.length()).map { list.getString(it) } else a.optString("lines").lines()
        return all.filter { it.isNotBlank() }.take(12).ifEmpty { throw ActionFailed("no lines") }
    }

    /** The one way anything happens on the phone, whoever asked for it. */
    private suspend fun execute(
        c: Command, beforeDispatch: (() -> Unit)? = null, timing: PlannerTiming? = null,
    ): String {
        timing?.queue()
        return hands.withCurrentInput {
            timing?.acquire()
            if (readOnly) throw ActionFailed("Read-only session")
            policy.refusal(c, visionEnabled)?.let { throw ActionFailed(it) }
            if (beforeDispatch != null) {
                if (!Call.active || Call.access !== access) throw ActionFailed("Session ended")
                beforeDispatch()
            }
            timing?.dispatch()
            when (c.verb) {
                "say" -> { showCaption(c.text); "said it" }
                "done", "note" -> "ok"
                else -> {
                    val clean = if (prefs.silent && c.ink != null) c.copy(ink = c.ink.copy(text = "")) else c
                    currentCoroutineContext()[ReplySteps]?.let { control().requirePlanned(clean, it) }
                    val c = control()
                    val trail = currentCoroutineContext()[WayTrail]
                    trail?.before(clean, clean.target?.let { if (it is Target.Ref) c.reader.element(it.id)?.title else (it as? Target.Named)?.text }, c::wayScreen)
                    c.perform(clean, prefs.confirmRisky).also { trail?.after(c::wayScreen) }
                }
            }.also { timing?.returned() }
        }
    }

    private suspend fun act(lines: List<String>): JSONObject {
        val launches = PhoneControl.instance?.launchWatch?.generation
        val steps = currentCoroutineContext()[ReplySteps]
        val last = steps?.last != false
        steps?.more = !last || lines.size > 1
        return actionBatch(lines, screen = { look(it, launches) }, lookAfterSuccess = last) { execute(it) }
            .also { if (BuildConfig.DEBUG) PhoneControl.instance?.noteLaunchReturn() }
    }

    /** Every line is checked before the first one is drawn, so a drawing is never left half done. */
    private suspend fun draw(lines: List<String>): JSONObject {
        val ready = lines.map { l -> Lines.parse(l).also { if (it.verb != "draw") throw BadLine("$l: not a draw line") } }
        val done = JSONArray()
        ready.forEach { done.put(execute(it)) }
        return JSONObject().put("ok", true).put("done", done)
    }

    private suspend fun find(target: String, mark: String, label: String, list: String, exact: Boolean): JSONObject {
        if (guide && list.isNotBlank()) return failed("Guide mode searches visible items only")
        if (Rules.norm(target).isEmpty()) return failed("find needs a target")
        if (list.isNotBlank() && list.trim().removePrefix("#").toIntOrNull() == null) return failed("list must be #N")
        val c = control()
        val names = LinkedHashSet<String>()
        val row = list.trim().removePrefix("#").toIntOrNull()
        // A sideways list starts at the reading side, so look along the text first and then back to the other end.
        val rtl = c.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val order = if (rtl) listOf("left", "right") else listOf("right", "left")
        val sides = ArrayDeque(order)
        val visual = !exact && pictureWords.containsMatchIn(target)
        lateinit var shown: Snapshot
        var first: Snapshot? = null
        var long: Pair<Element, NameList>? = null
        var trip: NameSearch.Trip? = null
        var candidates = emptyList<Element>()
        /** False when nothing is left on that side. */
        suspend fun scroll(line: String) = try { execute(Lines.parse(line)); true } catch (e: ActionFailed) {
            if ("nothing moved" !in e.message.orEmpty()) throw e
            false
        }
        val pages = object : NamePages {
            override val sideways = row != null

            override suspend fun names(): List<String> {
                shown = c.look()
                currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
                if (shown.hidden) throw ActionFailed("Screen unavailable. Ask the user to switch to the target app.")
                val bounds = row?.let { id ->
                    shown.elements.firstOrNull { it.id == id && it.node.isScrollable && ScreenReader.sideways(it.node) }?.box
                        ?: throw ActionFailed("List #$id is no longer visible; inspect the current screen.")
                }
                candidates = if (bounds == null) shown.elements else shown.elements.filter {
                    !it.node.isScrollable && bounds.contains(it.box.centerX(), it.box.centerY())
                }
                if (first == null) first = shown
                long = if (row == null) c.nameList(shown) else null
                if (row != null) candidates.filter { it.label.isNotEmpty() }.mapTo(names) { it.label.substringBefore(" · ").take(40) }
                return ScreenReader.names(candidates)
            }

            override fun now() = SystemClock.uptimeMillis()
            override fun list() = long?.second
            override suspend fun goTo(position: Int) = try {
                execute(Command("scroll", Target.Ref(long!!.first.id), text = "to", with = PhoneControl.POSITION, ms = position.toLong()))
                true
            } catch (_: NotReachable) { false }
            override suspend fun again() = c.again()
            override suspend fun more() = long?.let { (element, now) -> c.loadsMore(element, now.total) } == true
            override suspend fun ownSearch() = c.ownSearch(shown, first)

            // The page may already hold it below or above: go straight there instead of paging.
            override suspend fun jump() = row == null && !guide && reveal(target)

            override suspend fun other(page: Int): Int {
                if (exact || !visionEnabled) return -1
                // A name in a long list is resolved locally. Avoid a network round trip per page.
                if (!visual && candidates.any { it.label.isNotBlank() } && !guide && (row != null || page > 0)) return -1
                val e = locate(c, target, visual, shown, candidates) ?: return -1
                candidates = candidates.map { if (it.id == e.id) e else it }
                return candidates.indexOf(e)
            }

            override suspend fun next(): Boolean {
                if (row == null) {
                    val lists = shown.elements.filter { it.node.isScrollable && !ScreenReader.sideways(it.node) }
                    return lists.any { !ScreenReader.atEnd(it.node) } && scroll("scroll down")
                }
                while (sides.isNotEmpty()) if (scroll("scroll ${sides.first()} #$row")) return true else sides.removeFirst()
                return false
            }

            override suspend fun back() = scroll(if (row == null) "scroll up" else "scroll ${if (sides.size == 2) order[1] else order[0]} #$row")
        }
        val found = NameSearch.run(target, if (guide) 0 else if (row != null) 20 else if (visual) NameSearch.DOWN else NameSearch.ALL, exact, visual, pages) { trip = it }
        fun stopped() = trip?.ended == NameSearch.Ended.OWN_SEARCH
        // A visual lookup may finish after the user has changed the target.
        currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
        val e = when (found) {
            NameSearch.Several -> return failed("Several items match. Use a fresh #N or ask which item.").put("screen", shown.describe())
            is NameSearch.Exact -> candidates[found.index]
            is NameSearch.Other -> candidates[found.index]
            is NameSearch.Similar -> if (found.titles.size > 1) {
                return failed("Nothing has exactly this name, and several are similar. Ask which one, or use its exact name.")
                    .put("similar", similar(found)).put("screen", shown.describe()).put("searched", trip!!.told())
                    .putOpt("hint", if (stopped()) c.pageSearch(shown, first) else null)
            } else candidates.getOrNull(found.index)
            NameSearch.None -> null
        }
        if (e != null) {
            val out = JSONObject().put("ok", true).put("found", true).put("element", e.line)
            if (found !is NameSearch.Other && !titled(e, target) && Titles.key(e.name) != Titles.key(target)) out.put("exact", false)
            // Only a similar one of a few screens: the exact one may still be further down.
            if (stopped() && found is NameSearch.Similar) out.put("searched", trip!!.told()).putOpt("hint", c.pageSearch(shown, first))
            // Opening the row and changing its switch are two targets, so the model gets both.
            candidates.filter { it !== e && it.control && it.name.isNotEmpty() && titled(e, it.name) }.singleOrNull()?.let { out.put("control", it.line) }
            if (mark.isBlank() || !prefs.drawing) {
                if (prefs.drawing) c.overlay.point(e.box.centerX(), e.box.centerY())
                return out
            }
            // Marked right here, on exactly what was found: nothing is left to a second guess.
            val shape = if (mark in setOf("circle", "box", "arrow")) mark else "circle"
            val icon = if (visual) " icon" else ""
            val words = if (prefs.silent) "" else label.replace("\"", "").replace("\n", " ").trim().take(60)
            val done = execute(Lines.parse("$shape #${e.id}$icon" + if (words.isEmpty()) "" else " \"$words\""))
            return out.put("marked", done).put("note", policy.markFeedback())
        }
        val latest = c.reader.read(keep = true)
        val out = JSONObject().put("ok", true).put("found", false)
            .put("hint", if (guide) "Guide the next visible step." else "Check app context, settings or search. Clarify if ambiguous.")
            .put("screen", latest.describe())
        if (found is NameSearch.Similar) out.put("similar", similar(found))
        if (row == null && !guide) c.pageSearch(latest, first)?.let { out.put("hint", it) }
        if (row != null && !guide) return out.put("searched", if (sides.isEmpty()) "both ends of the sideways list" else "up to 20 horizontal scrolls")
            .put("items_in_it", JSONArray(names.take(60))).put("hint", "if one of these is what the user means, call find again with that exact name and the same list")
        val rows = latest.elements.filter { it.node.isScrollable && ScreenReader.sideways(it.node) }
        if (rows.isNotEmpty() && !guide) out.put("not_searched", "these lists move sideways; call find again with list: " + rows.take(4).joinToString("; ") { it.line })
        return out.put("searched", if (guide) "this screen only" else trip!!.told())
    }

    private fun similar(found: NameSearch.Similar) = JSONArray(found.titles.take(Titles.MOST).map { it.take(60) })

    /** Asks the fast model which element looks like [target]. Null when it knows none. */
    private suspend fun locate(c: PhoneControl, target: String, visual: Boolean, shown: Snapshot, candidates: List<Element>): Element? {
        val frame = c.withScreenshot(access, 2500) { shot ->
            val sheet = if (visual) Icons.sheet(shot, candidates, c.resources.displayMetrics.density) else null
            try { jpeg(sheet ?: shot) to (sheet != null) } finally { sheet?.recycle() }
        } ?: return null
        val id = withTimeoutOrNull(8000) {
            currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
            modelWait { brain.locate(target, frame.first, shown.describe(), frame.second) }
        }
        val original = candidates.find { it.id == id } ?: return null
        // The model saw an older frame. Never point at a replacement window or row.
        currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
        val latest = c.reader.read()
        val fresh = latest.elements.firstOrNull { it.id == original.id }
        if (latest.app != shown.app || fresh == null || fresh.node != original.node ||
            fresh.label != original.label || fresh.box != original.box
        ) throw ActionFailed("The visual target changed. Inspect the current screen.")
        return fresh
    }

    private fun titled(e: Element, name: String) = e.label.isNotEmpty() && e.titles.any { Titles.key(it) == Titles.key(name) }

    private suspend fun reveal(target: String): Boolean = try {
        execute(Command("scroll", Target.Named(target), text = "to", with = PhoneControl.LOADED))
        true
    } catch (_: NotReachable) {
        false
    }

    private suspend fun check(question: String): JSONObject {
        val screen = look()
        return withTimeout(8000) {
            val image = picture()
            modelWait { brain.check(question.ifBlank { "Is the task done?" }, image, screen) }
        }
    }

    private val visionEnabled get() = !readOnly && prefs.vision

    override suspend fun picture(): String? = if (!visionEnabled) null else PhoneControl.instance?.withScreenshot(access, 2500, ::jpeg)

    override fun window(): Any? = if (readOnly) null else runCatching { PhoneControl.instance?.scrollWindow() }.getOrNull()

    /** Reads the app names once, before the first request needs them. */
    fun warm() {
        if (readOnly || guide) return
        try { apps() } catch (_: RuntimeException) { /* The first request reads them again. */ }
        ways?.load()
    }

    /** The gate's question to the fast model, in screen pixels. */
    suspend fun risky(x: Int, y: Int): Boolean {
        val (w, h) = control().screenSize()
        val image = picture() ?: return true
        return modelWait { brain.risky(image, x * 1000 / w, y * 1000 / h) }
    }

    private fun task(op: String, text: String): JSONObject {
        val ok = JSONObject().put("ok", true)
        when (op) {
            "delegate" -> {
                if (text.isBlank()) throw ActionFailed("delegate needs text")
                if (guide) throw ActionFailed("Guide mode: no delegation")
                if (planning) throw ActionFailed("another delegated task is still running")
                val t = Task(tasks.size + 1, text, "running").also(tasks::add)
                delegate(t)
                ok.put("task_id", t.id).put("note", "Task started. Its result arrives as a [note].")
            }
            "add" -> ok.put("task_id", Task(tasks.size + 1, text, "waiting").also(tasks::add).id)
            "stop" -> stop()
            else -> ok.put("tasks", JSONArray(tasks.takeLast(8).map { "#${it.id} ${it.state}: ${it.text}" }))
        }
        return ok
    }

    private fun delegate(t: Task) {
        var note: String? = null
        val job = scope.launch {
            note = delegatedNote(t.id, { t.state = it }, if (brain.plansOnChatGpt) CHATGPT_FAILED else "") {
                phone.delegated {
                    brain.plan(t.text, { userWords(Call.state.value.lines) }, apps(), look = { look() to picture() }, run = { command, timing ->
                        timed({ true }) { execute(command, timing = timing) }
                    })
                }
            }
        }
        planner = job
        // Only now, so the live model may use the phone as soon as it reads the note.
        job.invokeOnCompletion { stopped ->
            if (stopped == null) note?.let(tellModel)
            taskEnded()
        }
    }

    override fun stop() { planner?.cancel() }

    private suspend fun contacts(name: String): JSONObject {
        if (!phoneBook.allowed) {
            throw ActionFailed("no contacts permission: search for the name inside the app")
        }
        val want = Rules.norm(name)
        if (want.isEmpty()) throw ActionFailed("give a name")
        val prompt = if (prefs.english) "Share matching phone numbers for ${name.take(60)} with the model?"
            else "مشاركة الأرقام المطابقة لاسم ${name.take(60)} مع النموذج؟"
        if (!control().overlay.confirm(prompt)) throw ActionFailed("Contact lookup declined. Do not retry.")
        currentCoroutineContext().ensureActive()
        if (!Call.active || control().isLocked()) throw ActionFailed("Call unavailable")
        val found = JSONArray()
        val seen = HashSet<String>()
        for (entry in phoneBook.entries()) {
            if (found.length() == 10) break
            val number = entry.normalized ?: entry.number
            if (Rules.norm(entry.name).contains(want) && seen.add(entry.name + number)) {
                found.put(JSONObject().put("name", entry.name).put("number", number))
            }
        }
        return JSONObject().put("ok", true).put("contacts", found)
    }

    companion object {
        fun jpeg(shot: Bitmap): String {
            StepTrace.mark("shot")
            val w = minOf(720, shot.width)
            val out = ByteArrayOutputStream()
            val scaled = shot.scale(w, shot.height * w / shot.width)
            try {
                scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            } finally {
                if (scaled !== shot) scaled.recycle()
            }
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        private val pictureWords = Regex("icon|logo|symbol|أيقون|ايقون|شعار|رمز", RegexOption.IGNORE_CASE)
        internal fun toolCatalog(): JSONArray {
            val target = JSONObject().put("type", "string").put("enum", JSONArray(Lines.SETTINGS.toList()))
            val params = JSONObject().put("type", "object").put("required", JSONArray(listOf("target")))
                .put("properties", JSONObject().put("target", target))
            return JSONArray(TOOLS).put(JSONObject().put("name", "settings")
                .put("description", "Open a system Settings page. Use network for the network overview, wifi for Wi-Fi, " +
                    "keyboard for on-screen input methods, battery_saver for Battery Saver. This never toggles a setting. Verify its contents before proceeding.")
                .put("parameters", params))
        }

        private const val LINES = """"parameters":{"type":"object","required":["lines"],"properties":{"lines":{"type":"array","items":{"type":"string"},"description":"One command per item."}}}"""
        private const val TOOLS = """[
{"name":"act","description":"Run phone command lines in order. Returns what was done and the new screen.",$LINES},
{"name":"draw","description":"Draw and write on the user's screen to explain or show where. Never acts.",$LINES},
{"name":"screen","description":"List the elements on the screen now."},
{"name":"find","description":"Find something by its name or by how it looks (for example: gear icon). Looks at the picture with a sharper eye than yours, and scrolls down the page until it is found. Returns its #N, or found=false.","parameters":{"type":"object","required":["target"],"properties":{"target":{"type":"string","description":"Its name, or its look with the word icon, in English or the user's language."},"exact":{"type":"boolean","description":"Match a complete label locally, ignoring case and Arabic spelling variants. Skip visual lookup."},"mark":{"type":"string","enum":["circle","box","arrow"],"description":"Draw this on it at once. Always set it when the user wants to be shown the thing."},"label":{"type":"string","description":"Optional 1-4 words beside the mark."},"list":{"type":"string","description":"The #N of a sideways-list: search all of it, left and right, instead of going down the page."}}}},
{"name":"check","description":"Verify one fact on the visible screen. Phrase it as a yes/no question.","parameters":{"type":"object","required":["question"],"properties":{"question":{"type":"string"}}}},
{"name":"say","description":"Show a short message to the user on screen.","parameters":{"type":"object","required":["text"],"properties":{"text":{"type":"string"}}}},
{"name":"task","description":"Task list and delegation.","parameters":{"type":"object","required":["op"],"properties":{"op":{"type":"string","enum":["delegate","add","status","stop"]},"text":{"type":"string"}}}},
{"name":"find_contact","description":"Phone numbers saved under a name.","parameters":{"type":"object","required":["name"],"properties":{"name":{"type":"string"}}}},
{"name":"remember","description":"Keep a lasting fact about the user for later calls.","parameters":{"type":"object","required":["text"],"properties":{"text":{"type":"string"}}}},
{"name":"forget","description":"Drop remembered facts that contain these words.","parameters":{"type":"object","required":["text"],"properties":{"text":{"type":"string"}}}},
{"name":"end_call","description":"Hang up, when the user says goodbye or asks to end the call."}
]"""
    }
}
