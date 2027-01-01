package app.jusvoq.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.AlarmClock
import android.telecom.TelecomManager
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

open class ActionFailed(message: String) : Exception(message)

/** Stopped for a permission prompt that may be in front. The next action must check for it again. */
internal class PromptStop(message: String) : ActionFailed(message)

/** Something is not in this page's tree, or the app cannot bring it on screen. Paging can still find it. */
internal class NotReachable(message: String) : ActionFailed(message)

/** The command is a complete sentence of the user that the phone understood itself. Only [Agent.shortcut] adds it, never a tool call. */
internal object OwnWords : kotlin.coroutines.AbstractCoroutineContextElement(OwnWordsKey)
internal object OwnWordsKey : kotlin.coroutines.CoroutineContext.Key<OwnWords>

/** The hands and eyes: reads the screen, takes pictures of it, taps and types. Idle outside a call. */
class PhoneControl : AccessibilityService() {
    private val prefs by lazy { Prefs(this) }
    private fun local(en: String, ar: String) = if (prefs.english) en else ar

    val reader = ScreenReader(this)
    private val device by lazy { DeviceControls(this) }
    lateinit var overlay: Overlay
        private set

    @Volatile private var lastChange = 0L

    // The late-prompt watch outlives the launch tool, never the service.
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val launchWatch = LaunchWatch(watchScope)
    private val volumeDowns = ArrayDeque<Long>()

    override fun onServiceConnected() {
        if (::overlay.isInitialized) overlay.hide(immediate = true)
        overlay = Overlay(this)
        instance = this
        LaunchWatch.current = launchWatch
        Call.update { it.copy(controlReady = true) }
        if (Call.active && !overlay.show()) CallService.overlayUnavailable()
        AccessSetup.connected(this)
        // A lock and unlock may deliver no window event, so the screen broadcasts end ownership too.
        epochs.invalidate()
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenState, android.content.IntentFilter().apply { WindowEpochs.SCREEN_ACTIONS.forEach(::addAction) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Debug builds: the computer (adb) can speak for the user. DUMP keeps other apps out.
        if (BuildConfig.DEBUG && Build.HARDWARE == "ranchu") androidx.core.content.ContextCompat.registerReceiver(
            this, asks, android.content.IntentFilter("app.jusvoq.android.ASK"), android.Manifest.permission.DUMP, null,
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
    }

    private val epochs = WindowEpochs()

    private val screenState = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) = epochs.onScreenState(i.action)
    }

    private val asks = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.getBooleanExtra("mute", false)) CallService.mute(true)
            // Emulator QA only: drop window events to model a lock and unlock that delivers none.
            if (i.hasExtra("quiet")) quietWindows = i.getBooleanExtra("quiet", false)
            i.getStringExtra("text")?.let(CallService::ask)
            if (i.hasExtra("play")) CallService.play(c)
            // tools/capture_screens.py: a synthetic reply with web sources, which otherwise need a signed-in plan.
            i.getStringExtra("reply")?.takeIf { Call.active }?.let { reply ->
                val pages = i.getStringExtra("sources").orEmpty().split(' ').filter(String::isNotEmpty)
                Call.endLine()
                Call.transcript(false, reply, WebSearch.sources(pages.map {
                    org.json.JSONObject().put("type", "url_citation").put("url", it)
                }))
                Call.endLine()
            }
            i.getStringExtra("replay")?.let { if (CallService.replaySpeech(it, i.getStringExtra("words"))) resultCode = 1 }
            // tools/speech_timing.py: a numbered boundary between trials, and the page a trial must reach.
            i.getStringExtra("mark")?.takeIf { it.length <= 12 && it.all(Char::isLetterOrDigit) }?.let(StepTrace::mark)
            i.getStringExtra("watch")?.let { app ->
                if (StepTrace.watch(this@PhoneControl, app, i.getStringExtra("label").orEmpty())) resultCode = 1
            }
            if (i.getBooleanExtra("tree", false)) {
                // Off the main thread: the nodes come from this process's own UI thread.
                val pending = goAsync()
                Thread {
                    runCatching { DebugTree.dump(this@PhoneControl) }.onSuccess { pending.setResult(1, it, null) }
                    pending.finish()
                }.start()
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        launchWatch.cancel()
        if (LaunchWatch.current === launchWatch) LaunchWatch.current = null
        if (instance === this) {
            instance = null
            Call.update { it.copy(controlReady = false) }
            if (Call.active) CallService.overlayUnavailable()
        }
        runCatching { unregisterReceiver(screenState) }
        epochs.invalidate()
        if (BuildConfig.DEBUG && Build.HARDWARE == "ranchu") runCatching { unregisterReceiver(asks) }
        if (::overlay.isInitialized) overlay.hide(immediate = true)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        launchWatch.cancel()
        watchScope.cancel()
        super.onDestroy()
    }

    internal val privateEpoch get() = epochs.private

    /** The same token means the phone stayed awake and unlocked. Null while it is off or locked. */
    internal val awakeEpoch: Any?
        get() = epochs.screen.takeIf { awake() }

    /** Asked directly: Android 11 can tell apps about a screen that went off a second late. */
    internal fun awake() = getSystemService(android.os.PowerManager::class.java).isInteractive && !isLocked()

    internal fun scrollWindow(): ScrollWindow? {
        if (Call.access.readOnly) return null
        val epoch = epochs.window
        if (isLocked()) return null
        val root = rootInActiveWindow ?: return null
        val app = root.packageName?.toString() ?: return null
        if (app.isBlank() || app == packageName || root.windowId < 0 || epoch !== epochs.window) return null
        return ScrollWindow(app, root.windowId, epoch)
    }

    override fun onInterrupt() = epochs.invalidate()

    @Volatile private var quietWindows = false

    /** What is visible now, or null while that is unreadable or [app] is not the app in front. */
    internal fun traceLook(app: String? = null): Int? = if (BuildConfig.DEBUG)
        reader.fingerprint()?.takeIf { app == null || rootInActiveWindow?.packageName == app } else null

    /** Walks the tree itself: Compose pages do not answer Android's search by text. */
    internal fun traceShows(app: String, label: String): Boolean {
        if (!BuildConfig.DEBUG) return false
        var budget = 500
        fun shows(n: android.view.accessibility.AccessibilityNodeInfo): Boolean = --budget >= 0 && n.isVisibleToUser &&
            (n.text?.toString() == label || (0 until n.childCount).any { i -> n.getChild(i)?.let(::shows) == true })
        return rootInActiveWindow?.takeIf { it.packageName == app }?.let(::shows) == true
    }

    private val ownWindows = HashSet<Int>()

    /** Our pointer and captions are no change of the page. Events about windows name no app, so those are told apart by their window. */
    private fun ours(event: AccessibilityEvent): Boolean {
        if (event.packageName == packageName) return true
        if (event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return false
        if (event.windowId in ownWindows) return true
        val mine = windows.any { it.id == event.windowId && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        if (mine) ownWindows += event.windowId
        return mine
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (BuildConfig.DEBUG) StepTrace.screenEvent()
        if (quietWindows) return
        epochs.onWindowEvent(event.eventType, event.packageName?.toString(), Call.access.restrictedPackage)
        if (!ours(event)) lastChange = SystemClock.uptimeMillis()
        val watch = scrollWatch
        if (watch != null && !watch.moved && event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED &&
            NativeActions.moved(watch.direction, event.scrollDeltaX, event.scrollDeltaY) && event.source == watch.node
        ) watch.moved = true
        // Debug benchmark only: when the window list first shows the demo without focus.
        val traced = lostTrace
        if (traced != null && event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED && focusOf(traced) != Focus.TARGET) {
            lostTrace = null
            android.util.Log.d("JusvoqLaunch", "lost ${SystemClock.elapsedRealtimeNanos()}")
        }
    }

    /** Emergency stop: volume-down three times within 1.2 seconds. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (Call.active && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        ) {
            volumeDowns.addLast(event.eventTime)
            while (volumeDowns.first() < event.eventTime - 1200) volumeDowns.removeFirst()
            if (volumeDowns.size >= 3) {
                volumeDowns.clear()
                CallService.stop(this)
            }
        }
        return false
    }

    fun screenSize(): Pair<Int, Int> =
        getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.let { it.width() to it.height() }

    fun isLocked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Count events delivered during dispatch, but always allow a quiet period after completion. */
    private suspend fun settle(
        quiet: Long = 250,
        max: Long = 1800,
        baseline: Long = lastChange,
        contentReady: Boolean = false,
        watchTree: Boolean = true,
    ) = ScreenSettle.await(SystemClock::uptimeMillis, { lastChange }, baseline, contentReady, quiet, max,
        if (watchTree) reader::print else null)

    /** Between two looks. [seen]: [lastChange] from before the last one. */
    internal suspend fun awaitChange(seen: Long, max: Long) = ScreenSettle.change(SystemClock::uptimeMillis, { lastChange }, seen, max)
    internal val changedAt get() = lastChange

    /** See [ScreenSettle.ready]. A target in another window than the active one, as in split screen, does not get the focus by waiting. */
    private suspend fun ready(node: AccessibilityNodeInfo?, max: Long = ScreenSettle.READY) = ScreenSettle.ready(SystemClock::uptimeMillis, { lastChange }, {
        val active = rootInActiveWindow?.windowId
        node != null && node.windowId != active || windows.any { it.isFocused && it.id == active }
    }, max, reader::print)

    /** Refuses a later step of one model reply when its target may now be something else. */
    internal fun requirePlanned(c: Command, steps: ReplySteps) {
        steps.refusal(c, reader::fingerprint) { id ->
            reader.element(id)?.let { e ->
                val shown = reader.read().elements
                ReplySteps.Seen(
                    activeWindow = e.node.windowId == rootInActiveWindow?.windowId, label = if (e.control) e.title else e.label,
                    editable = e.node.isEditable,
                    sameLabel = shown.count { it.label == e.label && it.name == e.name && it.node.isClickable == e.node.isClickable },
                )
            }
        }?.let { throw ActionFailed(it) }
    }

    /** What the model gets to see. A page that is still opening reads as empty, so give it a moment. */
    suspend fun look(): Snapshot {
        launchWatch.await()
        val end = SystemClock.uptimeMillis() + EMPTY_MS
        while (true) {
            val seen = lastChange
            val left = end - SystemClock.uptimeMillis()
            reader.read(keep = true).let { if (it.hidden || it.elements.isNotEmpty() || left <= 0) return it }
            awaitChange(seen, minOf(250, left))
        }
    }

    // A split-screen or recents transition can leave an app visible even if it isn't active.
    private fun privateScreen() = isLocked() || rootInActiveWindow?.packageName == packageName || windows.any {
        it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
            it.root?.packageName == packageName
    }

    private fun canCapture(owner: SessionAccess = Call.access) =
        owner.canCaptureFor(Call.access, Call.active) && prefs.vision && !privateScreen() &&
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword != true

    /** Check on both sides of the asynchronous capture in case focus or consent changes. */
    internal suspend fun <T> withScreenshot(owner: SessionAccess, timeout: Long, consume: (Bitmap) -> T): T? {
        // A picture for a model must show the screen after any late prompt was answered.
        launchWatch.await()
        return withTimeoutOrNull(timeout) {
            repeat(5) {
                currentCoroutineContext().ensureActive()
                if (!canCapture(owner)) return@withTimeoutOrNull null
                shoot()?.let { image ->
                    try {
                        if (!canCapture(owner)) return@withTimeoutOrNull null
                        val result = consume(image)
                        return@withTimeoutOrNull result.takeIf { owner.canCaptureFor(Call.access, Call.active) }
                    } finally {
                        image.recycle()
                    }
                }
                delay(180)
            }
            null
        }
    }

    private suspend fun shoot(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, Dispatchers.Default.asExecutor(), object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val copy = r.hardwareBuffer.use { buffer ->
                    if (!cont.isActive) return
                    val hw = Bitmap.wrapHardwareBuffer(buffer, r.colorSpace)
                    try { hw?.copy(Bitmap.Config.ARGB_8888, false) } finally { hw?.recycle() }
                }
                cont.resume(copy) { _, dropped, _ -> dropped?.recycle() }
            }

            override fun onFailure(errorCode: Int) = cont.resume(null)
        })
    }

    /** The gate's questions that need a model. Set during a call. */
    @Volatile var judgeRisk: (suspend (x: Int, y: Int) -> Boolean)? = null

    /** Runs one command through the gate and returns a short description of what happened. [known]: see [press]. */
    suspend fun perform(c: Command, confirmRisky: Boolean, known: Pair<Element, Snapshot>? = null): String {
        currentCoroutineContext().ensureActive()
        // Never act while a late-prompt watch could still answer a prompt.
        val promptLeft = launchWatch.await(consume = true)
        currentCoroutineContext().ensureActive()
        if (!Call.active) throw ActionFailed("Call ended")
        if (Call.access.readOnly) throw ActionFailed("This session is read-only.")
        if (c.acts && prefs.guide) throw ActionFailed("Guide mode cannot act.")
        if (c.verb == "press" && c.text == "screenshot" && !canCapture()) throw ActionFailed("Screenshots unavailable.")
        if (isLocked() && c.acts) throw ActionFailed(LOCKED)
        // The agent must not press buttons in its own settings (for example to turn confirmations off).
        if (c.blockedByPrivateScreen { privateScreen() }) {
            throw ActionFailed("Jusvoq itself is in front: open another app first")
        }
        // The first action after a launch whose notification prompt may still be up.
        // It stays set until an action gets through with no prompt in front, so an action that was
        // stopped or cancelled leaves the next one guarded too.
        val awaiting = launchedPrompt?.takeIf { notificationPending(it.target) }
        if (awaiting == null) {
            launchedPrompt = null
            return act(c, confirmRisky, promptLeft, null, known)
        }
        landing = null
        val probe = FocusProbe(awaiting.target)
        // The window list trails the screen, so wait until a prompt that was on the screen by the
        // end of the launch's prompt window must show in it. Only while the permission is pending.
        if (awaiting.traced) android.util.Log.d("JusvoqLaunch", "hold ${SystemClock.elapsedRealtimeNanos()}")
        return guardFirstAction(
            probe, awaiting.until,
            stop = { guard, ran ->
                if (awaiting.traced) android.util.Log.d("JusvoqLaunch", "held ${SystemClock.elapsedRealtimeNanos()}")
                promptStop(guard, if (ran == null) "" else "It came up as this action ran ($ran), so do not repeat it.")
            },
            release = { launchedPrompt = null },
            // Opening an app always replaces what the last launch left here.
            replaced = { launchedPrompt !== awaiting },
            landed = { landing?.let { page -> ScreenSettle.came(SystemClock::uptimeMillis) { focusOf(page) == Focus.TARGET } } == true },
        ) {
            if (awaiting.traced) android.util.Log.d("JusvoqLaunch", "held ${SystemClock.elapsedRealtimeNanos()}")
            act(c, confirmRisky, promptLeft, probe, known)
        }
    }

    /** The app whose page the running step asked for. */
    @Volatile private var landing: String? = null

    private suspend fun act(c: Command, confirmRisky: Boolean, promptLeft: Boolean, probe: FocusProbe?, known: Pair<Element, Snapshot>?): String {
        currentCoroutineContext().ensureActive()
        if (!Call.active) throw ActionFailed("Call ended")
        if (promptStillInFront(promptLeft, isController(rootInActiveWindow?.packageName), false)) throw PromptStop(PROMPT_PENDING)
        touchCheck = probe
        try {
            return runVerb(c, confirmRisky, known)
        } finally {
            touchCheck = null
        }
    }

    /** The first action after a pending launch, checked again right before each touch it sends. */
    @Volatile private var touchCheck: FocusProbe? = null

    private suspend fun beforeTouch() {
        val probe = touchCheck ?: return
        val guard = checkFocus(probe)
        if (guard != Guard.CLEAR) throw promptStop(guard)
    }

    private fun promptStop(guard: Guard, ran: String = "") = PromptStop(when {
        guard == Guard.CONTROLLER && ran.isEmpty() -> PROMPT_PENDING
        guard == Guard.CONTROLLER -> "$PROMPT_START $ran Ask the user to respond, then inspect the screen."
        ran.isEmpty() -> PROMPT_HIDDEN
        else -> "$PROMPT_START $ran $HIDDEN_ADVICE"
    })

    private inner class FocusProbe(val target: String) : FocusScreen {
        override fun now() = SystemClock.uptimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
        override fun focus() = focusOf(target)
    }

    /**
     * Who has input focus. The window list shows an app losing focus to a new prompt well before
     * it lists the prompt's hidden window, so this reads the focus first.
     */
    private fun focusOf(target: String): Focus {
        if (isLocked()) return Focus.OTHER
        val all = windows
        val apps = all.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
        val focused = apps.firstOrNull { it.isFocused }
        if (focused == null) {
            return when {
                apps.any { it.root == null } -> Focus.HIDDEN
                // The shade, or Jusvoq's own confirmation, has focus.
                all.any { it.isFocused } -> Focus.OTHER
                else -> Focus.NONE
            }
        }
        val owner = focused.root?.packageName?.toString() ?: return Focus.HIDDEN
        return when {
            isController(owner) -> Focus.CONTROLLER
            owner == target -> Focus.TARGET
            else -> Focus.OTHER
        }
    }

    private suspend fun runVerb(c: Command, confirmRisky: Boolean, known: Pair<Element, Snapshot>?): String {
        return when (c.verb) {
            "settings" -> openSettings(c.text, c.app)
            "switch" -> when (c.with) {
                Ways.RINGER -> { pulse(); device.run(c) }
                Ways.BRIGHTNESS -> Ways.brightness(c.text, WayHands("", confirmRisky))
                else -> {
                    val (app, label) = if (c.app.isEmpty()) "" to "" else exactApp(c.app)
                    if (app == packageName) throw ActionFailed("Jusvoq does not change its own settings. The user can do it in Settings")
                    Ways.turn(Way.of(c.with)!!, c.text == "on", label, Build.VERSION.SDK_INT, WayHands(app, confirmRisky, asked = currentCoroutineContext()[OwnWordsKey] != null))
                }
            }
            "open" -> openApp(c.text)
            "link" -> openUrl(c.text)
            "search" -> openResults(c.with, c.text)
            "route" -> openRoute(c.text, c.with)
            // ACTION_DIAL only fills in the number. The user presses the call button.
            "dial" -> handOver(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", c.text, null)),
                getSystemService(TelecomManager::class.java)?.defaultDialerPackage, "the dialer")
            "chat" -> handOver(Intent(Intent.ACTION_VIEW, "whatsapp://send?phone=${c.text}".toUri()), DevicePhoneBook.WHATSAPP, "the chat")
            "click" -> press(c.target!!, confirmRisky, long = false, retry = known == null, known = known)
            "hold" -> press(c.target!!, confirmRisky, long = true)
            "type" -> type(c, confirmRisky)
            "scroll" -> scroll(c)
            "set", "do" -> own(c, confirmRisky)
            "drag" -> {
                val a = place(c.target!!)
                val z = place(c.to!!)
                val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                if (kotlin.math.hypot(a.x - z.x, a.y - z.y) <= touchSlop * 2) {
                    throw ActionFailed("Drag too short. Use click instead.")
                }
                val screen = reader.read()
                if (screen.hidden || screen.elements.any {
                        it.box.contains(a.x.toInt(), a.y.toInt()) &&
                            Rules.ask(it.names, screen.texts) != Rules.Ask.NOTHING
                    }) throw ActionFailed("Cannot drag an unidentified or sensitive control.")
                val baseline = lastChange
                gesture(a.x.toInt(), a.y.toInt(), z.x.toInt(), z.y.toInt(), 450)
                settle(baseline = baseline)
                "dragged"
            }
            "press" -> {
                if (c.text == "enter") approveEnter()
                key(c.text)
            }
            "wait" -> { delay(c.ms); "waited" }
            "alarm", "timer" -> clock(c)
            "torch", "volume", "media" -> {
                pulse()
                device.run(c)
            }
            "draw" -> {
                if (!prefs.drawing) throw ActionFailed("Drawing disabled")
                val ink = c.ink!!
                val (w, h) = screenSize()
                val maxArea = w.toLong() * h / 4
                val seen = reader.read().elements.filter {
                    it.label.isNotEmpty() && it.box.width().toLong() * it.box.height() < maxArea
                }
                val places = ink.places.map { place(it) }.toMutableList()
                if (places.isNotEmpty()) snap(ink, places.last(), seen)?.let { places[places.size - 1] = it }
                if (ink.icon && places.isNotEmpty()) places[places.size - 1] = iconOf(places.last())
                val on = places.lastOrNull { it.node != null }?.name.orEmpty()
                // A label that only repeats the name already written there is noise.
                val clean = if (on.isNotEmpty() && ink.shape in POINTING && ink.shape != "label" && ink.text.trim().equals(on.substringBefore(" · ").trim(), true)) ink.copy(text = "") else ink
                if (!prefs.drawing || !Call.active) throw ActionFailed("Drawing disabled")
                overlay.draw(clean, places, seen.map { it.box })
                // Saying what it landed on lets the model notice and fix a wrong spot.
                if (on.isNotEmpty()) "drew ${ink.shape} on ${if (ink.icon) "the icon of " else ""}\"${on.take(50)}\"" else "drew ${ink.shape}"
            }
            else -> throw ActionFailed("unknown command '${c.verb}'")
        }
    }

    /** Narrows a target to the picture inside it: from the app's own tree, else from the screen picture. */
    private suspend fun iconOf(p: Place): Place {
        val n = p.node ?: return p
        val density = resources.displayMetrics.density
        val icon = Icons.node(n, density)
        if (p.box.width() < p.box.height() * 1.6f && icon == null) return p // already icon-shaped
        icon?.let { return Place(Rect().also(it::getBoundsInScreen), it, p.name, host = p.box, labelOwner = n) }
        val found = withScreenshot(Call.access, 1500) { Icons.inPicture(it, p.box, density) }
            ?: throw ActionFailed("no icon found inside \"${p.name.take(40)}\": use box #N, or circle X Y R")
        return Place(found, n, p.name, Rect(found).apply { offset(-p.box.left, -p.box.top) }, p.box)
    }

    /** A drawing meant for an element but given as rough coordinates is put exactly on that element. */
    private fun snap(ink: Ink, p: Place, seen: List<Element>): Place? {
        if (p.node != null || ink.shape !in POINTING) return null
        val (w, h) = screenSize()
        val e = if (ink.shape == "box" || ink.shape == "ellipse") {
            if (ink.nums.size < 2) return null
            val r = Rect(p.box.left, p.box.top, p.box.left + ink.nums[0] * w / 1000, p.box.top + ink.nums[1] * h / 1000)
            seen.map { it to overlap(it.box, r) }.filter { it.second > 0.45f }.maxByOrNull { it.second }?.first
        } else {
            val x = p.box.left
            val y = p.box.top
            seen.filter { it.box.contains(x, y) }.minByOrNull { it.box.width().toLong() * it.box.height() }?.takeIf {
                // A circle of a very different size was meant as a shape, not as a pointer.
                val r = (ink.nums.firstOrNull() ?: 0) * (w + h) / 2000f
                val centred = kotlin.math.abs(x - it.box.centerX()) < it.box.width() * 0.2f && kotlin.math.abs(y - it.box.centerY()) < it.box.height() * 0.3f
                ink.shape != "circle" || centred && r in minOf(it.box.width(), it.box.height()) * 0.3f..maxOf(it.box.width(), it.box.height()) * 0.8f
            }
        } ?: return null
        return Place(e.box, e.node, e.label)
    }

    /** Shared area over total area, 0..1. */
    private fun overlap(a: Rect, b: Rect): Float {
        val i = Rect()
        if (!i.setIntersect(a, b)) return 0f
        val s = i.width().toFloat() * i.height()
        return s / (a.width().toFloat() * a.height() + b.width().toFloat() * b.height() - s)
    }

    /** Screen pixels for any target; elements keep their node so drawings can follow them. */
    private suspend fun place(t: Target): Place {
        resolve(t)?.let { return Place(it.box, it.node, it.label) }
        val (w, h) = screenSize()
        t as Target.At
        val x = (t.x * w / 1000).coerceIn(0, w - 1)
        val y = (t.y * h / 1000).coerceIn(0, h - 1)
        return Place(Rect(x, y, x, y), null)
    }

    /** Prefer the overview. Vendor builds without a matching action fall back to Settings. */
    private suspend fun openSettings(page: String, app: String = ""): String {
        val about = if (app.isEmpty()) "" else exactApp(app).first
        val action = when (page) {
            "home" -> android.provider.Settings.ACTION_SETTINGS
            "about" -> android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS
            "wifi" -> android.provider.Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> android.provider.Settings.ACTION_SOUND_SETTINGS
            "apps" -> android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "battery_saver" -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
            "language" -> android.provider.Settings.ACTION_LOCALE_SETTINGS
            "notifications" -> "android.settings.NOTIFICATION_SETTINGS"
            "accessibility" -> android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
            "storage" -> android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "date_time" -> android.provider.Settings.ACTION_DATE_SETTINGS
            "location" -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "default_apps" -> android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS
            "network" -> android.provider.Settings.ACTION_WIRELESS_SETTINGS
            "keyboard" -> android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS
            // https://developer.android.com/reference/android/provider/AlarmClock#ACTION_SHOW_ALARMS
            "alarms" -> AlarmClock.ACTION_SHOW_ALARMS
            // https://developer.android.com/reference/android/provider/AlarmClock#ACTION_SHOW_TIMERS
            "timers" -> AlarmClock.ACTION_SHOW_TIMERS
            // https://developer.android.com/reference/android/provider/Settings#ACTION_DATA_USAGE_SETTINGS
            "data_usage" -> android.provider.Settings.ACTION_DATA_USAGE_SETTINGS
            // https://developer.android.com/reference/android/provider/Settings#ACTION_VPN_SETTINGS
            "vpn" -> android.provider.Settings.ACTION_VPN_SETTINGS
            // https://developer.android.com/reference/android/provider/Settings#ACTION_CAST_SETTINGS
            "cast" -> android.provider.Settings.ACTION_CAST_SETTINGS
            // https://developer.android.com/reference/android/provider/Settings#ACTION_APPLICATION_DETAILS_SETTINGS
            "app_info" -> android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            "app_notifications" -> android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
            // https://developer.android.com/reference/android/provider/Settings#ACTION_APP_LOCALE_SETTINGS
            "app_language" -> if (Build.VERSION.SDK_INT >= 33) android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
                else throw ActionFailed("this Android version has no language page for one app")
            else -> throw ActionFailed("Unknown settings page")
        }
        return SettingsNavigation.request(page) { destination ->
            currentCoroutineContext().ensureActive()
            val baseline = lastChange
            val target = if (destination == "home") android.provider.Settings.ACTION_SETTINGS else action
            val intent = settingsIntent(target, if (target == action) about else "")
            // Only a page of another app must replace the window in front. Within Settings nothing may need to change.
            val page = intent.resolveActivity(packageManager)?.packageName
            val left = rootInActiveWindow?.takeIf { page != null && it.packageName != null && it.packageName != page }?.windowId
            val end = SystemClock.uptimeMillis() + ARRIVAL_MS
            try {
                StepTrace.mark("launch")
                pulse()
                startActivity(intent)
                StepTrace.mark("started")
            } catch (e: RuntimeException) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (target == AlarmClock.ACTION_SHOW_ALARMS || target == AlarmClock.ACTION_SHOW_TIMERS) throw ActionFailed("the clock app has no such page")
                return@request false
            }
            landing = page
            settle(baseline = baseline)
            if (left != null && ScreenSettle.arrived(SystemClock::uptimeMillis, end) { rootInActiveWindow?.windowId == left })
                settle(contentReady = true)
            StepTrace.mark("settled")
            true
        }
    }

    /** NEW_TASK alone can resume the last subpage instead of the requested one. [app]: the package a page is about. */
    private fun settingsIntent(action: String, app: String) = Intent(action)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).apply {
            if (app.isEmpty()) return@apply
            if (action == android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS) putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, app)
            else data = Uri.fromParts("package", app, null)
        }

    /** Package and label of the one app with exactly this name. A similar app is somebody else's setting. */
    private fun exactApp(name: String): Pair<String, String> {
        val all = launcherApps()
        val app = all.find { it.second == name }?.second ?: AppNames(all).find(QuickRequest.normalized(name))
            ?: throw ActionFailed("no single installed app is called exactly \"${name.take(60)}\"")
        return app to (labelOf(app) ?: name)
    }

    private val states by lazy { PhoneStates(this) }

    /** One look for a way. The same for the shipped ways and the user's own ones, while they are learned and when they run. */
    internal fun wayScreen(s: Snapshot = reader.read()): WayScreen {
        val front = rootInActiveWindow?.windowId
        return WayScreen(s.app, s.elements.filter { it.on != null || it.level != null || it.node.isClickable || it.tab != null }.map {
            WayScreen.Part(it.id, it.own, it.on, it.level, it.node.isClickable, it.node.isEnabled, it.node.windowId == front, it.names, it.tab)
        }, s.elements.map { it.own } + s.page, s.texts, s.proof, s.view)
    }

    private fun known(part: WayScreen.Part, seen: Snapshot?): Pair<Element, Snapshot> =
        seen?.elements?.find { it.id == part.id }?.let { it to seen } ?: throw ActionFailed("The screen changed. Inspect it again.")

    private suspend fun readyForStep() {
        currentCoroutineContext()[ChatInputGuard]?.awaitCurrent()
        currentCoroutineContext().ensureActive()
        if (!Call.active || Call.access.readOnly || prefs.guide) throw ActionFailed("Action cancelled")
        if (isLocked()) throw ActionFailed(LOCKED)
    }

    /** Every step goes through [perform], so it is checked like a step a model chose. A press lands on what was just looked at. */
    internal fun replayPhone(confirmRisky: Boolean) = object : ReplayPhone {
        private var seen: Snapshot? = null
        override fun now() = SystemClock.uptimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
        override suspend fun ready() = readyForStep()
        override suspend fun open(line: String) { perform(Lines.parse(line), confirmRisky) }
        private var changed = 0L
        override suspend fun change(ms: Long) = awaitChange(changed, ms)
        override suspend fun look(): WayScreen {
            changed = lastChange
            return wayScreen(reader.read().also { seen = it })
        }
        override suspend fun press(part: WayScreen.Part) { perform(Command("click", Target.Ref(part.id)), confirmRisky, known(part, seen)) }
        override suspend fun reveal(title: String) { perform(Command("scroll", Target.Named(title), text = "to"), confirmRisky) }
    }

    /** [app]: the package whose page is meant. It remembers the last look, so a press lands on what was just checked. */
    private inner class WayHands(private val app: String, private val confirmRisky: Boolean, override val asked: Boolean = false) : WayPhone {
        private val origin = rootInActiveWindow?.packageName?.toString()
        private var page = ""
        private var seen: Snapshot? = null

        override fun now() = SystemClock.uptimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
        override fun state(way: Way) = states.of(way)
        override fun light() = states.light

        override suspend fun ready() = readyForStep()

        override suspend fun open(page: WayPage): String? {
            if (page.samsung && !Build.MANUFACTURER.equals("samsung", ignoreCase = true)) return null
            val intent = settingsIntent(page.action, if (page.forApp) app else "")
            // "android" is the system's own chooser, not a page.
            val owner = intent.resolveActivity(packageManager)?.packageName?.takeIf { it != "android" } ?: return null
            // An older page left open there would come up after Back instead of the app the user was in.
            if (origin != owner) {
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                if (page.passing) intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
            }
            pulse()
            try { startActivity(intent) } catch (_: RuntimeException) { return null }
            this.page = owner
            return owner
        }

        private var changed = 0L
        override suspend fun change(ms: Long) = awaitChange(changed, ms)

        override suspend fun look(): WayScreen {
            changed = lastChange
            return wayScreen(reader.read().also { seen = it })
        }

        private fun known(part: WayScreen.Part) = known(part, seen)

        override suspend fun press(part: WayScreen.Part) {
            press(Target.Ref(part.id), confirmRisky, long = false, retry = false, known = known(part))
        }

        override suspend fun pressOff(part: WayScreen.Part) {
            press(Target.Ref(part.id), confirmRisky, long = false, retry = false, known = known(part), off = true)
        }

        override suspend fun set(part: WayScreen.Part, percent: Int) {
            own(Command("set", Target.Ref(part.id), text = percent.toString()), confirmRisky, known(part))
        }

        override suspend fun more() = try { scroll(Command("scroll", text = "down")); true } catch (_: ActionFailed) { false }

        /** Only while one of the pages opened here is in front, so Back never closes something of the user's. */
        override suspend fun back(times: Int): Boolean {
            // The user was in Settings already. Only a window opened on top of the page goes away again.
            val inside = origin == page
            // Elsewhere the page was opened without older ones below it, so all of its windows are from here.
            var left = if (inside) times - 1 else times + 1
            while (left-- > 0) {
                // A closing window leaves a moment without a readable one, and Android drops a Back before the next one has the focus.
                val read = now() + BACK_MS
                while (now() < read && windows.none { it.isFocused && it.id == rootInActiveWindow?.windowId }) delay(40)
                if (left < times) delay(FOCUS_MS)
                val front = rootInActiveWindow?.packageName?.toString()
                if (front == null || front != page && front != "com.android.systemui") break
                currentCoroutineContext().ensureActive()
                val window = rootInActiveWindow?.windowId
                if (!performGlobalAction(GLOBAL_ACTION_BACK)) return false
                val end = now() + BACK_MS * 2
                while (now() < end && rootInActiveWindow.let { it == null || it.windowId == window }) delay(40)
            }
            return inside || origin != null && rootInActiveWindow?.packageName == origin
        }
    }

    private suspend fun openApp(name: String): String {
        val (label, target, watch) = resolveLaunch(
            name, launcherEntries(), { it.activityInfo.packageName }, { it.loadLabel(packageManager).toString() },
        ) { prefs.autoAllowNotifications && it != packageName && notificationPending(it) }
        val intent = packageManager.getLaunchIntentForPackage(target)
            ?: throw ActionFailed("$label cannot be opened")
        // Remember it even without the opt-in: a prompt Android hides from us must still stop the next action.
        val pending = target != packageName && notificationPending(target)
        launchedPrompt = if (pending) LaunchedPrompt(target, firstActionUntil(null, SystemClock.uptimeMillis()), false) else null
        // Debug emulator only: the two synthetic apps from tools/ log launch timing events.
        val benchmark = BuildConfig.DEBUG && Build.HARDWARE == "ranchu" &&
            (target == "app.jusvoq.fixture" || target == "app.jusvoq.notifydemo")
        if (benchmark) {
            launchReturn = true
            android.util.Log.d("JusvoqLaunch", "dispatch ${SystemClock.elapsedRealtimeNanos()}")
        }
        pulse()
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // A splash window can already report the destination package while its content is still empty.
        val end = SystemClock.uptimeMillis() + 12_000
        var firstContent: Long? = null
        while (SystemClock.uptimeMillis() < end) {
            if (benchmark) android.util.Log.d("JusvoqLaunch", "probe ${SystemClock.elapsedRealtimeNanos()}")
            val seen = lastChange
            val root = rootInActiveWindow
            if (isController(root?.packageName)) break
            if (root?.packageName == target && root.childCount > 0) {
                val observed = SystemClock.uptimeMillis()
                if (reader.read().app == target) {
                    firstContent = observed
                    if (benchmark) android.util.Log.d("JusvoqLaunch", "ready ${SystemClock.elapsedRealtimeNanos()}")
                    break
                }
            }
            awaitChange(seen, 100)
        }
        // If a controller appears before app content, preserve its full verification window.
        val window = if (watch && firstContent != null) LaunchWindow(SystemClock.uptimeMillis(), firstContent) else null
        // The prompt guards below count from here, so a launch keeps the plain event wait.
        settle(contentReady = firstContent != null, watchTree = false)
        if (benchmark) android.util.Log.d("JusvoqLaunch", "settled ${SystemClock.elapsedRealtimeNanos()}")
        if (pending) {
            val until = firstActionUntil(firstContent, SystemClock.uptimeMillis())
            launchedPrompt = LaunchedPrompt(target, until, benchmark)
            if (benchmark) {
                // The end of the prompt window, on the clock the demo logs with.
                val horizon = until - PROMPT_SEEN_LAG_MS - SystemClock.uptimeMillis()
                android.util.Log.d("JusvoqLaunch", "horizon ${SystemClock.elapsedRealtimeNanos() + horizon * 1_000_000}")
                lostTrace = target
            }
        }
        if (watch) {
            val screen = PromptScreen(this, label, target, Call.access)
            if (window != null && rootInActiveWindow?.packageName == target) {
                // The content is up and nothing asked yet. Finish the late-prompt window after
                // returning: the next action and screen read wait for it.
                launchWatch.start(target, window, screen) {
                    if (benchmark) android.util.Log.d("JusvoqLaunch", "watched ${SystemClock.elapsedRealtimeNanos()}")
                }
            } else {
                // A prompt is already in front, or no content appeared. Answer it before returning.
                launchWatch.start(target, window ?: LaunchWindow(SystemClock.uptimeMillis()), screen)
                try {
                    launchWatch.await(consume = true)
                } catch (e: CancellationException) {
                    launchWatch.cancel()
                    throw e
                }
            }
        }
        if (benchmark) {
            val mode = if (watch) "checked" else "skipped"
            android.util.Log.d("JusvoqLaunch", "$mode ${SystemClock.elapsedRealtimeNanos()}")
        }
        if (isController(rootInActiveWindow?.packageName)) throw PromptStop(PROMPT_PENDING)
        if (rootInActiveWindow?.packageName != target && reader.read().app != target && !late(target)) {
            // A late prompt can take the screen while the launch finishes. Focus leaves the app
            // before the hidden prompt is listed, so give it time to settle, then give the same stop
            // as the next action would, instead of "did not come to the foreground".
            val prompt = launchedPrompt?.target == target && notificationPending(target)
            when (if (prompt) checkFocus(FocusProbe(target)) else Guard.CLEAR) {
                Guard.HIDDEN -> throw PromptStop(PROMPT_HIDDEN)
                Guard.CONTROLLER -> throw PromptStop(PROMPT_PENDING)
                Guard.CLEAR -> throw ActionFailed("Started $label, but it did not come to the foreground. Inspect the screen.")
            }
        }
        return "opened $label"
    }

    /**
     * One more look at a screen that was not there in time. True when [app] is in front now. A permission window ends the look,
     * and so does a hidden one while [app] may still ask for notifications: that needs the user, not time.
     */
    private suspend fun late(app: String): Boolean {
        fun front() = rootInActiveWindow?.packageName
        if (front() == app) return true
        if (launchedPrompt?.target == app && focusOf(app) == Focus.HIDDEN) return false
        ScreenSettle.came(SystemClock::uptimeMillis) { front() == app || isController(front()) }
        if (front() != app) return false
        settle(contentReady = true)
        return front() == app
    }

    /** The app just launched while its notification permission was still pending. Kept until an action gets through. */
    @Volatile private var launchedPrompt: LaunchedPrompt? = null

    /** [until]: when the first action may run. [traced]: a debug benchmark launch. */
    private class LaunchedPrompt(val target: String, val until: Long, val traced: Boolean)

    // Debug benchmark only: the demo whose first loss of focus is logged.
    @Volatile private var lostTrace: String? = null

    // Debug benchmark only: set by a fixture launch, consumed when its tool response is ready.
    @Volatile private var launchReturn = false

    internal fun noteLaunchReturn() {
        if (!launchReturn) return
        launchReturn = false
        android.util.Log.d("JusvoqLaunch", "returned ${SystemClock.elapsedRealtimeNanos()}")
    }

    private fun launcherEntries() = if (Call.active && Call.access.readOnly) emptyList() else packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    fun launcherApps() = launcherEntries()
        .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
        .distinct().sortedBy { it.first }

    /** Straight to the clock app: no dial to turn. */
    private suspend fun clock(c: Command): String {
        val alarm = c.verb == "alarm"
        val intent = Intent(if (alarm) AlarmClock.ACTION_SET_ALARM else AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (c.text.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, c.text)
        if (alarm) intent.putExtra(AlarmClock.EXTRA_HOUR, (c.ms / 60).toInt()).putExtra(AlarmClock.EXTRA_MINUTES, (c.ms % 60).toInt())
        else intent.putExtra(AlarmClock.EXTRA_LENGTH, c.ms.toInt())
        val baseline = lastChange
        pulse()
        try { startActivity(intent) } catch (_: Exception) { throw ActionFailed(CLOCK_REFUSED) }
        settle(baseline = baseline)
        return if (alarm) LocalReply.alarmReceipt(c.ms) else LocalReply.timerReceipt(c.ms)
    }

    private suspend fun openUrl(url: String): String {
        if (!Rules.urlAllowed(url)) throw ActionFailed("this kind of link is not allowed")
        val before = rootInActiveWindow?.packageName
        val baseline = lastChange
        pulse()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            throw ActionFailed("no app can open this link")
        }
        val end = SystemClock.uptimeMillis() + 2500
        while (SystemClock.uptimeMillis() < end && rootInActiveWindow?.packageName == before) delay(60)
        settle(baseline = baseline)
        return "opened link"
    }

    private fun labelOf(app: String) = try {
        packageManager.getApplicationInfo(app, 0).loadLabel(packageManager).toString()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }

    /** The app's own page for [ask], or null when it does not take one. Launcher apps are visible without another query. */
    private fun accepted(ask: AppLinks.Ask, target: String): Intent? = ask.intent(target).takeIf { intent ->
        packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.exported == true
    }

    /** Android answers with its own chooser when the user has not picked a browser. */
    private fun browsers() = listOfNotNull(
        packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, "https://".toUri()).addCategory(Intent.CATEGORY_BROWSABLE),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName, "com.android.chrome",
    ).filter { it != "android" }

    private suspend fun openResults(name: String, words: String): String {
        val target = AppLinks.app(name)?.takeIf { it == AppLinks.GOOGLE || labelOf(it) != null }
            ?: resolveLaunch(name, launcherEntries(), { it.activityInfo.packageName }, { it.loadLabel(packageManager).toString() }) { false }.app
        for (ask in AppLinks.search(target, words)) for (app in ask.app?.let(::listOf) ?: browsers()) {
            val intent = accepted(ask, app) ?: continue
            val label = labelOf(app) ?: continue
            openIn(app, label, intent)
            return if (ask.plays) AppLinks.asked(label) else if (shows(app, words)) AppLinks.results(label) else AppLinks.unseen(label, AppLinks.RESULTS)
        }
        throw ActionFailed("${labelOf(target) ?: name} ${AppLinks.NO_SEARCH}")
    }

    private suspend fun openRoute(place: String, by: String): String {
        val label = labelOf(AppLinks.MAPS) ?: throw ActionFailed("Google Maps ${AppLinks.NOT_INSTALLED}")
        val intent = accepted(AppLinks.route(place, by), AppLinks.MAPS) ?: throw ActionFailed("$label ${AppLinks.NO_SEARCH}")
        openIn(AppLinks.MAPS, label, intent)
        return if (shows(AppLinks.MAPS, place)) AppLinks.directions(label) else AppLinks.unseen(label, AppLinks.DIRECTIONS)
    }

    /** Like a launch: a first start can ask for notifications, so the next action waits for that prompt. */
    private suspend fun openIn(app: String, label: String, intent: Intent) {
        fun guard() {
            launchedPrompt = if (app != packageName && notificationPending(app))
                LaunchedPrompt(app, firstActionUntil(null, SystemClock.uptimeMillis()), false) else null
        }
        guard()
        val inFront = rootInActiveWindow?.packageName == app
        val baseline = lastChange
        pulse()
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            throw ActionFailed("$label ${AppLinks.NO_SEARCH}")
        }
        val end = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < end && rootInActiveWindow?.packageName != app && !isController(rootInActiveWindow?.packageName)) delay(60)
        settle(baseline = baseline)
        val there = late(app)
        // The app was in front before, and a slow page in it gives no sign for a while.
        if (there && inFront && lastChange == baseline && ScreenSettle.came(SystemClock::uptimeMillis) { lastChange != baseline }) settle(contentReady = true)
        guard()
        if (isController(rootInActiveWindow?.packageName)) throw PromptStop(PROMPT_PENDING)
        if (!there) throw ActionFailed("$label ${AppLinks.NOT_IN_FRONT}. Inspect the screen")
        if (inFront && lastChange == baseline) throw ActionFailed("$label ${AppLinks.UNCHANGED}. Inspect the screen")
    }

    /** Is any of [words] on the app's page? A welcome or sign-in page never has one, and results need a moment to load. */
    private suspend fun shows(app: String, words: String): Boolean {
        // The search field of a video app shows the words before any result does. What to play is chosen from the list, so wait for that.
        val media = AppLinks.media(app)
        val end = SystemClock.uptimeMillis() + if (media) LIST_MS else RESULTS_MS
        while (true) {
            val seen = lastChange
            val page = reader.read().elements.filter { it.node.packageName == app }.map { it.label }
            val found = AppLinks.shows(words, page.joinToString("\n"))
            if (found && (!media || page.count { AppLinks.shows(words, it) } > 1)) return true
            if (isController(rootInActiveWindow?.packageName)) throw PromptStop(PROMPT_PENDING)
            if (SystemClock.uptimeMillis() >= end || rootInActiveWindow?.packageName != app) return found
            awaitChange(seen, 150)
        }
    }

    /** Gives a number to one app and waits until that app is in front. No message here may hold the number. */
    private suspend fun handOver(intent: Intent, target: String?, what: String): String {
        val before = rootInActiveWindow?.packageName
        val baseline = lastChange
        pulse()
        try {
            startActivity(intent.setPackage(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            throw ActionFailed("no app can open $what")
        }
        landing = target
        fun arrived() = rootInActiveWindow?.packageName.let { if (target != null) it == target else it != null && it != before }
        val end = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < end && !arrived() && !isController(rootInActiveWindow?.packageName)) delay(60)
        settle(baseline = baseline)
        if (!arrived()) ScreenSettle.came(SystemClock::uptimeMillis) { arrived() || isController(rootInActiveWindow?.packageName) }
        if (isController(rootInActiveWindow?.packageName)) throw PromptStop(PROMPT_PENDING)
        if (!arrived()) throw ActionFailed("Requested $what, but it did not come to the foreground.")
        return "opened $what"
    }

    /** The element a target names (a visible text gets up to 3 s to appear), or null for plain X Y. */
    private suspend fun resolve(t: Target): Element? = when (t) {
        is Target.At -> null
        is Target.Named -> named(t.text).first
        is Target.Ref -> {
            val e = reader.element(t.id) ?: throw ActionFailed("element #${t.id} is gone: look at the new screen")
            if (!e.node.refresh() || !e.node.isVisibleToUser) throw ActionFailed("element #${t.id} is no longer on screen")
            // A list can reuse the same row object for another item after a scroll.
            val now = ScreenReader.fullLabel(e.node)
            if (!e.node.isEditable && e.label.isNotEmpty() && now != e.label && ScreenReader.ownLabel(e.node) != e.label) {
                throw ActionFailed("element #${t.id} changed to \"${now.take(60)}\"")
            }
            if (!e.node.isEditable && e.label.isEmpty() && e.name.isNotEmpty() && !e.same(screenSize().second)) throw ActionFailed("element #${t.id} is not \"${e.name.take(60)}\" any more: look at the new screen")
            e.at(Rect().also(e.node::getBoundsInScreen))
        }
    }

    /** An element together with the screen it is on. A name was just looked up there, so that needs no second read. */
    private suspend fun target(c: Command): Pair<Element, Snapshot> {
        val t = c.target
        if (t !is Target.Named) return (t?.let { resolve(it) } ?: throw ActionFailed("Choose an element")) to reader.read()
        if (c.verb == "set") {
            // The words often belong to a text beside the slider.
            val screen = reader.read()
            val sliders = screen.elements.filter { ScreenReader.isSlider(it.node) }
            // Among sliders alone, the name of the row is the name of the slider.
            val i = ScreenText.meant(t.text, sliders.map { ScreenText.Called(it.label, it.name, shared = false, usable = true) })
                ?: throw ActionFailed("several sliders match \"${t.text}\": use #N")
            if (i >= 0) return sliders[i] to screen
        }
        return named(t.text)
    }

    /** Late content gets a moment, but only for the exact name. A name that is only similar is reported, never used. */
    private suspend fun named(target: String): Pair<Element, Snapshot> {
        val start = SystemClock.uptimeMillis()
        while (true) {
            val late = SystemClock.uptimeMillis() - start > EXACT_MS
            val seen = lastChange
            val screen = reader.read()
            val called = screen.elements.map { it.called }
            val i = ScreenText.meant(target, called, late)
            if (i != null && i >= 0) return screen.elements[i] to screen
            if (i == null || late) {
                val similar = ScreenText.similar(target, called).map { k -> screen.elements[k].let { e -> e.field.ifEmpty { e.titles.singleOrNull() ?: e.title } to "#${e.id}" } }
                if (i == null) throw ActionFailed(Titles.several(target, similar))
                if (similar.isNotEmpty()) throw ActionFailed(Titles.none(target, similar))
            }
            if (SystemClock.uptimeMillis() - start > 3000) throw ActionFailed("\"$target\" is not on screen")
            awaitChange(seen, 150)
        }
    }

    /**
     * [known]: the element and the screen it was just found on, so it needs no second search. Such a caller looks for the result
     * itself, so the press does not wait for a quiet screen first, except while a permission prompt is still possible.
     * [off]: see [WayPhone.pressOff]. [rebuilt]: the row that took the place of the first one, see [RebuiltRow]. Everything is checked again for it.
     */
    private suspend fun press(t: Target, confirmRisky: Boolean, long: Boolean, retry: Boolean = true, known: Pair<Element, Snapshot>? = null, off: Boolean = false,
        rebuilt: Pair<Element, Snapshot>? = null): String {
        var found = rebuilt ?: known ?: if (t is Target.Named) named(t.text) else null
        var e = found?.first ?: resolve(t)
        fun spot() = if (e != null) Place(e!!.box, e!!.node) else null
        var p = spot() ?: place(t)
        overlay.point(p.x.toInt(), p.y.toInt())
        // Only a tap at a place has to wait for the page. Every check below must see it as it is after that wait.
        if (e?.node?.let { ScreenText.presses(NodeItem(it), long) } == null && ready(e?.node)) {
            found = found?.let { (old, _) -> reader.read().let { now -> refound(old, now)?.to(now) } ?: throw NotSent("The button changed. Inspect it again.") }
            e = found?.first ?: resolve(t)
            p = spot() ?: place(t)
        }
        val x = p.x.toInt()
        val y = p.y.toInt()
        // Before reading and checking the screen: the user sees at once what is about to be pressed, and the
        // pointer is there before the press changes the screen.
        overlay.point(x, y)
        val screen = found?.second ?: reader.read()
        // For X Y presses, the smallest element under the point tells us what it is.
        val under = e ?: screen.elements.filter { it.box.contains(x, y) && (it.label.isNotEmpty() || it.control && it.name.isNotEmpty()) && !it.node.isScrollable }
            .minByOrNull { it.box.width().toLong() * it.box.height() }
        val label = under?.label.orEmpty()
        val window = under?.node?.windowId ?: rootInActiveWindow?.windowId
        val title = under?.title.orEmpty()
        val said = local("Press \"${title.take(80)}\"", "الضغط على \"${title.take(80)}\"")
        // The switch as it is now, after any wait above.
        if (off && (under == null || !Ways.turnsOff(under.title, under.on))) throw NotSent("The button changed. Inspect it again.")
        val names = under?.names ?: listOf("")
        val confirmed = approve(said, if (off) Ways.withoutAllow(names) else names, screen, x, y, confirmRisky)
        val check = if (under == null) PressCheck.VALID else checkPress(under, window, x, y, confirmed)
        if (under != null && check != PressCheck.VALID) {
            if (check.mayLookAgain(confirmed, named = known != null || t is Target.Named, again = rebuilt != null)) {
                ready(under.node, max = 160) // a page that builds one row anew is often still building the others
                val fresh = reader.read(keep = true)
                val row = if (fresh.app != screen.app) null else RebuiltRow.pressable(under, fresh.elements, fresh.texts) {
                    RebuiltRow.Look(it.own, it.on, it.control, it.node.isClickable, it.node.windowId, if (off) Ways.withoutAllow(it.names) else it.names)
                }
                if (row != null) return press(t, confirmRisky, long, retry = false, known, off, rebuilt = row to fresh)
            }
            // A settings subtitle may load between lookup and action. Resolve the unique
            // name once more, in the same window, and repeat every safety check.
            if (!confirmed && retry && t is Target.Named && !Rules.isSend(label) && !Rules.needsConfirm(label, screen.texts) &&
                under.titles.singleOrNull()?.let(Rules::norm) == Rules.norm(t.text)) {
                // Until the text has loaded.
                ready(under.node, max = 160)
                val fresh = reader.read(keep = true)
                val item = fresh.elements.singleOrNull {
                    it.node.windowId == under.node.windowId && it.node.isClickable && it.node.isEnabled &&
                        it.label.isNotEmpty() && it.titles.singleOrNull()?.let(Rules::norm) == Rules.norm(t.text)
                }
                if (item != null && fresh.app == screen.app && item.box.contains(x, y)) {
                    return press(Target.Ref(item.id), confirmRisky, long, retry = false)
                }
            }
            if (confirmed) throw ActionFailed("Confirmed target changed. Cancelled. Do not retry.")
            throw NotSent("The button changed. Inspect it again.")
        }

        val target = e?.node?.let { (ScreenText.presses(NodeItem(it), long) as NodeItem?)?.node }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val before = reader.fingerprint()
        val baseline = lastChange
        beforeTouch()
        // The user can have been faster. Another press would turn it on again, so this is the last look before it.
        if (off && under?.node?.let(::stillOn) != true) throw NotSent("The button changed. Inspect it again.")
        if (target?.performAction(action) != true) {
            if (confirmed && target != null) throw ActionFailed("Confirmed action failed. Do not retry.")
            if (confirmed && !sameConfirmedWindow(window, rootInActiveWindow?.windowId)) {
                throw ActionFailed("Confirmed window changed. Cancelled. Do not retry.")
            }
            gesture(x, y, x, y, if (long) 650 else 60)
        }
        val done = if (title.isEmpty()) "pressed" else "pressed \"${title.take(60)}\""
        if (known != null && touchCheck == null) return done
        settle(baseline = baseline)
        return PressReceipt.of(done, before, reader.fingerprint())
    }

    /**
     * The same element on a newer screen. Its summary may have loaded meanwhile, its title may not differ. A page that settles can build
     * all of its rows anew, as Android 11's Wi-Fi panel does. Then it is the only one there with the same title, kind and state.
     */
    private fun refound(old: Element, now: Snapshot): Element? {
        val title = Titles.key(Titles.of(old.own))
        val alike = now.elements.filter { title.isNotEmpty() && Titles.key(Titles.of(it.own)) == title }
        return now.elements.find { it.id == old.id } ?: alike.singleOrNull { it.node == old.node } ?:
            RebuiltRow.same(old, now.elements) { RebuiltRow.Look(it.own, it.on, it.control, it.node.isClickable, it.node.windowId, it.names) }
    }

    /** Asks the app itself for the state of the switch in [row]. What Android remembers of it can be a tenth of a second old. */
    private fun stillOn(row: AccessibilityNodeInfo): Boolean {
        if (!row.refresh()) return false
        val item = NodeItem(row)
        val switch = if (item.checkable) item else ScreenText.inner(item) as? NodeItem ?: return false
        return switch.node.refresh() && switch.checked
    }

    private fun validPress(item: Element, window: Int?, x: Int, y: Int, confirmed: Boolean) = checkPress(item, window, x, y, confirmed) == PressCheck.VALID

    private fun checkPress(item: Element, window: Int?, x: Int, y: Int, confirmed: Boolean): PressCheck {
        val node = item.node
        val active = if (confirmed) rootInActiveWindow?.windowId else window
        val refreshed = node.refresh()
        val bounds = if (refreshed) Rect().also(node::getBoundsInScreen) else null
        val reason = when {
            !refreshed -> PressCheck.REBUILT
            window != node.windowId || (confirmed && !sameConfirmedWindow(window, active)) -> PressCheck.WINDOW
            !node.isVisibleToUser -> PressCheck.HIDDEN
            !node.isEnabled -> PressCheck.DISABLED
            bounds?.contains(x, y) != true -> PressCheck.MOVED
            confirmed && bounds != item.box -> PressCheck.RESIZED
            !item.same(screenSize().second, strict = confirmed) -> PressCheck.CHANGED
            else -> PressCheck.VALID
        }
        // Diagnostic metadata only for the inert test application.
        if (BuildConfig.DEBUG && Build.HARDWARE == "ranchu" && confirmed &&
            node.packageName?.toString() == "app.jusvoq.fixture") {
            android.util.Log.d("JusvoqFixture", "window=$window current=${node.windowId} active=$active before=${item.box} " +
                "after=$bounds refreshed=$refreshed result=$reason")
        }
        return reason
    }

    /** The gate, and then proof that the same app is still in front. True when the user explicitly confirmed. */
    private suspend fun approve(what: String, names: List<String>, screen: Snapshot, x: Int, y: Int, confirmRisky: Boolean): Boolean {
        val confirmed = gate(what, names, screen, x, y, confirmRisky)
        currentCoroutineContext().ensureActive()
        if (!Call.active || privateScreen() || (rootInActiveWindow?.packageName?.toString().orEmpty() != screen.app && reader.read().app != screen.app)) {
            throw NotSent("The screen changed. Inspect it again.")
        }
        return confirmed
    }

    /** [names]: the element's label, then the action's own name if it has one. Any of them can make it sensitive. */
    private suspend fun gate(what: String, names: List<String>, screen: Snapshot, x: Int, y: Int, confirmRisky: Boolean): Boolean {
        val asks = Rules.ask(names, screen.texts)
        // A sensitive step is never learned, whatever the user answers.
        if (asks != Rules.Ask.NOTHING) currentCoroutineContext()[WayTrail]?.spoil(WayTrail.Why.SENSITIVE)
        when {
            isController(rootInActiveWindow?.packageName) -> ask(what)
            asks == Rules.Ask.CONFIRM -> ask(what)
            asks == Rules.Ask.SEND -> if (!overlay.confirmSend(what)) throw ActionFailed("the user cancelled $what")
            // Nothing here can be checked by name, so a person decides.
            screen.hidden -> ask(local("Press on an unreadable window", "الضغط على نافذة يخفيها أندرويد (مثل طلب صلاحية)"))
            confirmRisky && names.first().isEmpty() && judgeRisk?.invoke(x, y) != false ->
                ask(local("Press an unidentified button", "الضغط على زر غير معروف"))
            else -> return false
        }
        return true
    }

    private suspend fun approveEnter() {
        val screen = reader.read()
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: throw ActionFailed("No input focus")
        if (focused.isPassword || Rules.needsConfirm("Submit", screen.texts)) {
            ask(local("Submit this form", "إرسال هذا النموذج"))
        } else {
            ask(local("Press Enter (may send this text)", "الضغط على إدخال (قد يرسل النص)"))
        }
        if (privateScreen() || !Call.active || findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != focused) {
            throw ActionFailed("Focus changed; Enter cancelled")
        }
    }

    private suspend fun ask(what: String) {
        currentCoroutineContext()[WayTrail]?.spoil(WayTrail.Why.USER_WAS_ASKED)
        if (!overlay.confirm(what)) throw ActionFailed("the user refused or did not answer: $what. Do not retry; ask them what they want")
    }

    /** A search page can take a moment to open its field. */
    private suspend fun focusedField(): AccessibilityNodeInfo? {
        val end = SystemClock.uptimeMillis() + 1_500
        while (SystemClock.uptimeMillis() < end) {
            val seen = lastChange
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }
            awaitChange(seen, 100)
        }
        return reader.read().elements.singleOrNull { it.node.isEditable }?.node
    }

    private suspend fun type(c: Command, confirmRisky: Boolean): String {
        val e = c.target?.let { resolve(it) }
        if (c.target is Target.At) press(c.target, confirmRisky, long = false)
        if (e != null) {
            if (!e.node.isEditable) throw ActionFailed("Not an editable field. Inspect the screen and click the search control first.")
            val x = e.box.centerX()
            val y = e.box.centerY()
            overlay.point(x, y)
            // A field that already has the focus needs no click and no wait for one.
            if (!e.node.isFocused) {
                val baseline = lastChange
                beforeTouch()
                e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val t = generateSequence(e.node) { it.parent }.take(6).firstOrNull { it.isClickable }
                if (t?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) gesture(x, y, x, y, 60)
                settle(150, 900, baseline)
            }
        }
        val field = e?.node?.takeIf { it.isEditable && it.refresh() }
            ?: focusedField()
            ?: throw ActionFailed("no text field is focused")
        if (c.target == null) pointAt(field)
        if (field.isPassword) ask(local("Enter a password", "كتابة كلمة مرور"))
        if (privateScreen() || !Call.active) throw ActionFailed("No active editable field")
        beforeTouch()
        // Counts from before the text goes in, so its own change event is not waited for a second time.
        val baseline = lastChange
        val text = c.text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            if (Build.VERSION.SDK_INT < 33) throw ActionFailed("this field does not accept text")
            val ic = inputMethod?.currentInputConnection ?: throw ActionFailed("this field does not accept text")
            ic.commitText(text, 1, null)
        }
        var entered: Long? = null
        if (c.enter) {
            settle(150, 700, baseline)
            approveEnter()
            if (!field.refresh() || !field.isFocused) throw ActionFailed("Focus changed; Enter cancelled")
            entered = lastChange
            if (!field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                throw ActionFailed("typed, but enter did not work: press the on-screen button")
            }
        }
        settle(baseline = entered ?: baseline)
        return if (field.isPassword) "typed the password" else "typed \"${text.take(60)}\""
    }

    /** The app's own list of actions decides, so the name and the element are both checked like a press. */
    private suspend fun own(c: Command, confirmRisky: Boolean, known: Pair<Element, Snapshot>? = null): String {
        val (e, screen) = known ?: target(c)
        val node = e.node
        val full = e.title
        val name = full.take(60)
        val x = e.box.centerX()
        val y = e.box.centerY()
        val action = actionFor(c, node)
        val slider = c.verb == "set"
        if (!slider) overlay.point(x, y) // a slider's pointer slides along it instead
        val said = when {
            slider -> local("Set \"${full.take(80)}\" to ${c.text}%", "ضبط \"${full.take(80)}\" على ${c.text}%")
            else -> local("\"${action.label.take(80)}\" on \"${full.take(80)}\"", "\"${action.label.take(80)}\" على \"${full.take(80)}\"")
        }
        val names = if (slider) e.names else e.names + listOf(action.label, c.text)
        val confirmed = approve(said, names, screen, x, y, confirmRisky)
        if (!validPress(e, node.windowId, x, y, confirmed)) {
            throw if (confirmed) ActionFailed("Confirmed target changed. Cancelled. Do not retry.") else NotSent("The element changed. Inspect it again.")
        }
        // The check above refreshed the element. What it offers now must still be what was approved.
        if (actionFor(c, node) != action) throw if (confirmed) ActionFailed("The element's actions changed. Inspect it again.") else NotSent("The element's actions changed. Inspect it again.")
        val range = node.rangeInfo
        val from = range?.current
        val args = if (range == null || !slider) null else Bundle().apply {
            val whole = range.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, NativeActions.value(c.text.toInt(), range.min, range.max, whole))
        }
        val baseline = lastChange
        beforeAction()
        if (args != null) slide(e.box, NativeActions.percent(range!!.current, range.min, range.max), c.text.toInt())
        if (!node.performAction(action.id, args)) {
            throw ActionFailed(if (confirmed) "Confirmed action failed. Do not retry." else "The app refused it. Inspect the screen.")
        }
        settle(baseline = baseline)
        if (args == null) return "did \"${action.label.take(40)}\" on \"$name\""
        val now = node.takeIf { it.refresh() }?.rangeInfo ?: return "asked to set \"$name\" to ${c.text}%, result unverified. Inspect the screen."
        val got = NativeActions.percent(now.current, now.min, now.max)
        if (now.current == from && kotlin.math.abs(got - c.text.toInt()) > 10) throw ActionFailed("the slider did not move: it is still at $got%")
        return "set \"$name\" to $got%" // some sliders only have a few steps
    }

    private fun actionFor(c: Command, node: AccessibilityNodeInfo): NodeAction {
        if (node.isPassword || node.packageName == packageName) throw ActionFailed("Not allowed on this element")
        if (c.verb == "set") {
            if (!ScreenReader.isSlider(node)) throw ActionFailed("Not a slider. Inspect the screen.")
            return NodeAction(android.R.id.accessibilityActionSetProgress, "")
        }
        val found = NativeActions.choose(c.text, ScreenReader.actions(node))
            ?: throw ActionFailed("this element has no single action \"${c.text.take(40)}\": use a name listed after \"can\"")
        // The app may give a plain action its own words, for example "Delete" for dismiss.
        return if (found.label.isBlank()) found.copy(label = c.text) else found
    }

    /** The pointer moves along a slider from the old value to the new one. Sliders follow the reading direction. */
    private fun slide(box: Rect, from: Int, to: Int) {
        fun along(percent: Int): Pair<Int, Int> = when {
            box.height() > box.width() -> box.centerX() to box.bottom - box.height() * percent / 100
            rtl -> box.right - box.width() * percent / 100 to box.centerY()
            else -> box.left + box.width() * percent / 100 to box.centerY()
        }
        val (x1, y1) = along(from)
        val (x2, y2) = along(to)
        overlay.drag(x1, y1, x2, y2, SLIDE_MS)
    }

    private val rtl get() = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL

    /** The last look before one of Android's own actions, the same as before a touch. */
    private suspend fun beforeAction() {
        beforeTouch()
        currentCoroutineContext().ensureActive()
        if (!Call.active || Call.access.readOnly || prefs.guide || privateScreen()) throw ActionFailed("Action cancelled")
    }

    /** Brings something the page already holds onto the screen, in one step instead of page by page. */
    private suspend fun reveal(t: Target): String {
        val e = when (t) {
            is Target.Named -> {
                val seen = reader.read()
                if (seen.hidden) throw ActionFailed("Screen unavailable")
                if (seen.elements.any { e -> e.label.isNotEmpty() && e.titles.any { Rules.norm(it) == Rules.norm(t.text) } }) return "\"${t.text.take(60)}\" is already on screen"
                reader.offScreen(t.text) ?: throw NotReachable("\"${t.text.take(60)}\" is not elsewhere in this page")
            }
            is Target.Ref -> reader.element(t.id)?.takeIf { it.node.refresh() && ScreenReader.elementLabel(it.node) == it.label }
                ?: throw ActionFailed("element #${t.id} is gone: look at the new screen")
            is Target.At -> throw ActionFailed("scroll to needs an element")
        }
        val node = e.node
        if (node.packageName == packageName || !ScreenReader.lists(node, android.R.id.accessibilityActionShowOnScreen)) {
            throw NotReachable("this element cannot be brought on screen: scroll instead")
        }
        val baseline = lastChange
        beforeAction()
        node.performAction(android.R.id.accessibilityActionShowOnScreen)
        settle(SCROLL_QUIET, baseline = baseline)
        if (!node.refresh() || !node.isVisibleToUser || ScreenReader.elementLabel(node) != e.label) {
            throw NotReachable("it could not be brought on screen: scroll instead")
        }
        val box = Rect().also(node::getBoundsInScreen)
        // Moves there without the ripple of a tap: nothing was pressed.
        overlay.drag(box.centerX(), box.centerY(), box.centerX(), box.centerY(), SLIDE_MS)
        return "scrolled to \"${e.label.take(60)}\""
    }

    /** The list a scroll without a name moves, as a search by name sees it. Null when there is none. */
    internal fun nameList(s: Snapshot): Pair<Element, NameList>? {
        val (w, h) = screenSize()
        val front = rootInActiveWindow?.windowId ?: return null
        fun can(e: Element, dir: String) = NativeActions.scroll(dir, e.node.actionList.map { it.id }) != null
        val list = s.elements.filter {
            it.node.isScrollable && it.node.windowId == front && it.box.contains(w / 2, h / 2) && !ScreenReader.sideways(it.node) && (can(it, "down") || can(it, "up"))
        }.minByOrNull { it.box.width().toLong() * it.box.height() } ?: return null
        val node = NodeItem(list.node)
        val rows = s.elements.filter { it.item?.list == node }.groupBy { it.item!!.nth }.values.mapNotNull { row ->
            row.firstOrNull { it.title.isNotBlank() }?.let { NameRow(Titles.of(it.title), it.item!!.position, it.title, plain = !it.node.isClickable) }
        }
        // A plain ListView also takes a position, but it rolls all the way there.
        val jumps = ScreenReader.lists(list.node, android.R.id.accessibilityActionScrollToPosition) && !node.kind.endsWith(".ListView")
        return list to NameList(rows, node.total, jumps, ScreenText.loading(node), can(list, "up"))
    }

    /**
     * Straight to one item of a list that offers it. It moves nothing step by step, so this only waits until that item is there with
     * its neighbours: the rows of the old place can still be known for a moment.
     */
    internal suspend fun goTo(list: AccessibilityNodeInfo, position: Int): String {
        val action = android.R.id.accessibilityActionScrollToPosition
        if (!list.refresh() || !list.isVisibleToUser || list.packageName == packageName || !ScreenReader.lists(list, action)) throw NotReachable("this list cannot go to a position")
        val box = Rect().also(list::getBoundsInScreen)
        beforeAction()
        val (from, to) = stroke(box, "down", 0.2f)
        overlay.drag(from.first, from.second, to.first, to.second, SLIDE_MS)
        val start = SystemClock.uptimeMillis()
        if (!list.performAction(action, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, position)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0)
            })) throw NotReachable("this list did not go to a position")
        while (true) {
            currentCoroutineContext().ensureActive()
            val seen = lastChange
            val spent = SystemClock.uptimeMillis() - start
            if (list.refresh()) {
                val rows = NodeItem(list).children.filter { it.visible }.toList()
                val at = rows.mapNotNull { it.position }
                val settled = at.isNotEmpty() && at.max() - at.min() + 1 == at.distinct().size && rows.all { ScreenText.full(it).isNotEmpty() || it.count > 0 }
                if (position in at && (settled || spent >= SCROLL_QUIET)) return "scrolled"
            }
            if (spent >= JUMP_MS) throw NotReachable("the list did not get to that position")
            awaitChange(seen, 40)
        }
    }

    /** Until something changed, or a moment later. */
    internal suspend fun again() = awaitChange(lastChange, 40)

    /** True when the list goes on now, after it said that it was at its end. */
    internal suspend fun loadsMore(list: Element, total: Int): Boolean {
        val end = SystemClock.uptimeMillis() + LOAD_MS
        while (true) {
            val seen = lastChange
            if (list.node.refresh() && (!ScreenReader.atEnd(list.node) || NodeItem(list.node).total > total)) return true
            if (SystemClock.uptimeMillis() >= end) return false
            awaitChange(seen, 150)
        }
    }

    /** The page's own search, as the model should read about it. [first]: the page before anything moved. Null when it has none. */
    internal fun pageSearch(now: Snapshot, first: Snapshot?): String? {
        fun of(s: Snapshot) = PageSearch.of(s.elements.map { it.searching }).let(s.elements::getOrNull)
        return of(now)?.let { PageSearch.told(it.line) } ?: first?.let(::of)?.let { PageSearch.told(null) }
    }

    private var pointedAt = "" // the page whose own search the model was told about
    private var pointedTime = 0L

    /** See [NamePages.ownSearch]. */
    internal fun ownSearch(now: Snapshot, first: Snapshot?): NamePages.OwnSearch {
        fun has(s: Snapshot?) = s != null && PageSearch.of(s.elements.map { it.searching }) >= 0
        val where = if (has(now)) NamePages.OwnSearch.SHOWN else if (has(first)) NamePages.OwnSearch.ABOVE else return NamePages.OwnSearch.NONE
        val page = "${rootInActiveWindow?.windowId} ${now.app} ${now.proof}"
        val time = SystemClock.uptimeMillis()
        val told = page == pointedAt && time - pointedTime < POINTED_MS
        pointedAt = page
        pointedTime = time
        return if (told) NamePages.OwnSearch.NONE else where
    }

    /** The same for a list that loads its items while it moves: the exact title through all pages first, then what is similar. */
    private suspend fun searchFor(t: Target.Named): String {
        val name = t.text.take(60)
        lateinit var seen: Snapshot
        var first: Snapshot? = null
        var list: Pair<Element, NameList>? = null
        var moved = false
        var trip: NameSearch.Trip? = null
        val pages = object : NamePages {
            override suspend fun names(): List<String> {
                currentCoroutineContext()[ChatInputGuard]?.requireCurrent()
                currentCoroutineContext().ensureActive()
                seen = reader.read()
                if (seen.hidden) throw ActionFailed("Screen unavailable")
                if (first == null) first = seen
                list = nameList(seen)
                return ScreenReader.names(seen.elements)
            }

            override fun now() = SystemClock.uptimeMillis()
            override fun list() = list?.second
            override suspend fun again() = this@PhoneControl.again()
            override suspend fun goTo(position: Int) = try { goTo(list!!.first.node, position); moved = true; true } catch (_: NotReachable) { false }
            override suspend fun more() = list?.let { (element, now) -> loadsMore(element, now.total) } == true
            override suspend fun ownSearch() = ownSearch(seen, first)
            override suspend fun jump() = try { reveal(t); true } catch (_: NotReachable) { false }.also { if (it) moved = true }
            override suspend fun next() = seen.elements.any { it.node.isScrollable && !ScreenReader.sideways(it.node) && !ScreenReader.atEnd(it.node) } && go("down")
            override suspend fun back() = go("up")
            private suspend fun go(dir: String) = try { scroll(Command("scroll", text = dir)); moved = true; true } catch (e: ActionFailed) {
                if (!e.message.orEmpty().startsWith("nothing moved")) throw e
                false
            }
        }
        return when (val found = NameSearch.run(t.text, NameSearch.ALL, exact = false, atOnce = false, pages) { trip = it }) {
            is NameSearch.Exact -> if (moved) "scrolled to \"${seen.elements[found.index].title.take(60)}\"" else "\"$name\" is already on screen"
            NameSearch.Several -> "\"$name\" is on screen more than once"
            is NameSearch.Similar -> throw ActionFailed(Titles.none(t.text, found.titles.map { title ->
                title to seen.elements.filter { title in it.titles }.singleOrNull()?.let { "#${it.id}" }.orEmpty()
            }) + ". Searched: ${trip!!.told()}." + pageSearch(seen, first)?.let { " $it" }.orEmpty())
            else -> throw ActionFailed("\"$name\" ${if (trip!!.sure) "is not in this list" else "was not found"}. Searched: ${trip!!.told()}." + pageSearch(seen, first)?.let { " $it" }.orEmpty())
        }
    }

    /** What a scroll is meant for. Without [node] only a swipe can move it. [finger]: where that swipe goes. */
    private class ScrollArea(val box: Rect, val node: AccessibilityNodeInfo?, val finger: Rect = box)

    /** Listens for the list's own report that it moved, only while a scroll runs. */
    private class ScrollWatch(val node: AccessibilityNodeInfo, val direction: String) {
        @Volatile var moved = false
    }

    @Volatile private var scrollWatch: ScrollWatch? = null

    /** Moves a list and reports what really happened, so the model never believes in a scroll that did nothing. */
    private suspend fun scroll(c: Command): String {
        if (c.with == POSITION) return goTo((c.target as? Target.Ref)?.let { reader.element(it.id) }?.node ?: throw NotReachable("that list is gone"), c.ms.toInt())
        if (c.text == "to") return (c.target as? Target.Named)?.takeIf { c.with != LOADED }?.let { searchFor(it) } ?: reveal(c.target!!)
        val dir = c.text
        val flat = dir == "left" || dir == "right"
        val before = reader.read()
        val area = listFor(c.target, flat, before) ?: middle(before, dir)
        val box = area.box
        val watch = area.node?.let { ScrollWatch(it, dir) }
        fun inside(s: Snapshot) = s.elements.filter { !it.node.isScrollable && it.label.isNotEmpty() && box.contains(it.box.centerX(), it.box.centerY()) }
        val old = inside(before)
        val previous = old.map { it.label to it.box }
        scrollWatch = watch
        try {
            // The list's own action first. An app can accept it and do nothing, and then a swipe gets its turn.
            for (native in listOf(true, false)) {
                val baseline = lastChange
                if (native) {
                    if (!scrollNatively(area, dir)) continue
                    settle(SCROLL_QUIET, baseline = baseline)
                } else {
                    swipe(area.finger, dir)
                    settle(baseline = baseline)
                }
                val new = inside(reader.read())
                val moved = watch?.moved == true
                if (!moved && previous.isNotEmpty() && previous == new.map { it.label to it.box }) continue
                if (!flat) return ScrollReceipt.vertical(dir, old.map { it.box.centerY() }, new.map { it.box.centerY() }, moved)
                return "scrolled $dir; the list now shows: " + new.map { Titles.of(it.own).take(30) }.distinct().take(8).joinToString(", ")
            }
        } finally {
            scrollWatch = null
        }
        throw ActionFailed("nothing moved: there is nothing more on the $dir side here. Try the opposite direction, or scroll another list with its #N")
    }

    /** False when the list offers no action for this direction or refuses it, so nothing has moved yet. */
    private suspend fun scrollNatively(area: ScrollArea, dir: String): Boolean {
        val node = area.node ?: return false
        if (!node.refresh() || !node.isVisibleToUser) return false
        val action = NativeActions.scroll(dir, node.actionList.map { it.id }) ?: return false
        // One page at most, never a fling: every item is in view before or after it. Where the list can
        // move by a part of its size, sideways keeps the overlap a swipe has.
        val args = if (Build.VERSION.SDK_INT >= 35 && (dir == "left" || dir == "right") && node.isGranularScrollingSupported) {
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT, 0.64f) }
        } else null
        beforeAction()
        val (from, to) = stroke(area.box, dir, 0.2f)
        overlay.drag(from.first, from.second, to.first, to.second, SLIDE_MS)
        return node.performAction(action, args)
    }

    /** The direction names the side whose hidden things appear, so the content and the finger move the other way. */
    private fun stroke(box: Rect, dir: String, share: Float): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val cx = box.centerX()
        val cy = box.centerY()
        val dx = (box.width() * share).toInt()
        val dy = (box.height() * share).toInt()
        return when (dir) {
            "down" -> (cx to cy + dy) to (cx to cy - dy)
            "up" -> (cx to cy - dy) to (cx to cy + dy)
            "right" -> (cx + dx to cy) to (cx - dx to cy)
            else -> (cx - dx to cy) to (cx + dx to cy)
        }
    }

    private suspend fun swipe(box: Rect, dir: String) {
        val flat = dir == "left" || dir == "right"
        // Sideways a little shorter and slower: a fling would jump over items nobody has seen yet.
        val share = if (flat) 0.32f else 0.38f
        if (((if (flat) box.width() else box.height()) * share).toInt() <= android.view.ViewConfiguration.get(this).scaledTouchSlop) {
            throw ActionFailed("Scroll target too small. Use the containing list.")
        }
        val (from, to) = stroke(box, dir, share)
        gesture(from.first, from.second, to.first, to.second, if (flat) 420 else 260)
    }

    /** Without a named list, the one a swipe through the middle of the screen would move. */
    private fun middle(now: Snapshot, dir: String): ScrollArea {
        val (w, h) = screenSize()
        val rest = ScrollArea(Rect(0, h / 5, w, h * 4 / 5), null)
        if (dir == "left" || dir == "right") return rest
        val front = rootInActiveWindow?.windowId ?: return rest
        val list = now.elements.filter {
            it.node.isScrollable && it.node.windowId == front && it.box.contains(w / 2, h / 2) && !ScreenReader.sideways(it.node) &&
                NativeActions.scroll(dir, it.node.actionList.map { a -> a.id }) != null
        }.minByOrNull { it.box.width().toLong() * it.box.height() } ?: return rest
        return ScrollArea(list.box, list.node, rest.box)
    }

    /** The list a scroll is meant for: the named one, the one around the named item, or the only sideways one. */
    private suspend fun listFor(t: Target?, flat: Boolean, now: Snapshot): ScrollArea? {
        if (t != null) {
            val p = place(t)
            var n = p.node
            while (n != null) {
                if (n.isScrollable && ScreenReader.sideways(n) == flat) return ScrollArea(Rect().also(n::getBoundsInScreen), n)
                n = n.parent
            }
            val x = p.box.centerX()
            val y = p.box.centerY()
            now.elements.filter { it.node.isScrollable && ScreenReader.sideways(it.node) == flat && it.box.contains(x, y) }
                .minByOrNull { it.box.width().toLong() * it.box.height() }?.let { return ScrollArea(it.box, it.node) }
            return p.box.takeIf { !it.isEmpty }?.let { ScrollArea(it, null) }
        }
        if (!flat) return null
        val rows = now.elements.filter { it.node.isScrollable && ScreenReader.sideways(it.node) }
        if (rows.size > 1) throw ActionFailed("several lists move sideways, say which: " + rows.take(5).joinToString("; ") { it.line })
        return rows.firstOrNull()?.let { ScrollArea(it.box, it.node) }
    }

    // Back can finish before Android publishes the next root. Probe only for readiness:
    // the destination can legitimately keep the same window (a fragment or a closed IME).
    // [sent]: when Back went out. [before]: the screen's fingerprint then.
    private suspend fun awaitBackRoot(session: SessionAccess, origin: Int?, sent: Long, before: Int?) {
        val started = SystemClock.uptimeMillis()
        val deadline = started + 1_200L
        var pause = 40L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!Call.active || Call.access !== session || session.readOnly) throw ActionFailed("Session ended")
            if (isLocked()) return
            val root = rootInActiveWindow
            if (root != null) {
                val owner = root.packageName?.toString()
                if (owner.isNullOrBlank() || owner == packageName || isController(owner)) return
                if (root.isPassword) return
                val ready = root.isVisibleToUser && (root.childCount > 0 ||
                    !root.text.isNullOrBlank() || !root.contentDescription.isNullOrBlank())
                val now = SystemClock.uptimeMillis()
                if (ready && (root.windowId != origin || now - started >= 400L)) return
                // The same window already shows something else, so the grace period can count from Back itself.
                if (ready && before != null && now - sent >= 400L && reader.fingerprint().let { it != null && it != before }) return
            }
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0L) return
            delay(minOf(pause, remaining))
            pause = minOf(pause * 2, 160L)
        }
    }

    private suspend fun key(k: String): String {
        val session = Call.access
        val origin = if (k == "back") rootInActiveWindow?.windowId else null
        val before = if (k == "back") reader.fingerprint() else null
        val baseline = lastChange
        val sent = SystemClock.uptimeMillis()
        when (k) {
            "screenshot" -> Unit // it would be in the picture
            "enter" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let(::pointAt)
            else -> pulse()
        }
        val ok = when (k) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "close_shade" -> {
                if (Build.VERSION.SDK_INT < 31) throw ActionFailed("this Android version cannot do that: press back closes an open shade")
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }
            "power_menu" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "lock" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            "screenshot" -> performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            "enter" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
            "volume_up", "volume_down" -> return "pressed $k, ${device.step(up = k == "volume_up")}"
            else -> throw ActionFailed("unknown key '$k'")
        }
        if (!ok) throw ActionFailed("key $k did not work")
        settle(baseline = baseline)
        if (k == "back") awaitBackRoot(session, origin, sent, before)
        return "pressed $k"
    }

    /** Shows that something is happening that has no place on the screen. */
    private fun pulse() = overlay.point(Pointer.NOWHERE, Pointer.NOWHERE)

    private fun pointAt(node: AccessibilityNodeInfo) {
        val box = Rect().also(node::getBoundsInScreen)
        if (!box.isEmpty) overlay.point(box.centerX(), box.centerY())
    }

    /** Our own touches must not look like the user taking over. */
    @Volatile var gesturing = false
        private set

    private suspend fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) {
        beforeTouch()
        // Our own floating buttons must not catch the agent's touch (it could hang up the call).
        overlay.setTouchable(false)
        gesturing = true
        try {
            // setTouchable(false) deliberately runs in NonCancellable; never dispatch a queued
            // gesture after the user has taken over during its window-manager delay.
            currentCoroutineContext().ensureActive()
            if (!Call.active || prefs.guide || privateScreen()) throw ActionFailed("Gesture cancelled")
            val path = Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                if (x1 != x2 || y1 != y2) lineTo(x2.toFloat(), y2.toFloat())
            }
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
            if (x1 != x2 || y1 != y2) overlay.drag(x1, y1, x2, y2, ms)
            val ok = suspendCancellableCoroutine { cont ->
                if (!cont.isActive) return@suspendCancellableCoroutine
                val sent = dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) = cont.resume(true)
                    override fun onCancelled(d: GestureDescription?) = cont.resume(false)
                }, null)
                if (!sent) cont.resume(false)
            }
            if (!ok) throw ActionFailed("the touch was interrupted")
        } finally {
            overlay.setTouchable(true)
            gesturing = false
        }
    }

    companion object {
        /** Shapes that mark an element, as opposed to free drawing. */
        private val POINTING = setOf("box", "ellipse", "circle", "arrow", "step", "label")
        private const val SLIDE_MS = 260L
        /** How long a page that reads as empty may take to show something. */
        private const val EMPTY_MS = 1_250L
        /** How long an exact name may take to appear before a similar one is reported. */
        private const val EXACT_MS = 1_500L
        // Lists report a movement about every 100 ms, so a shorter silence already means that they stopped.
        private const val SCROLL_QUIET = 180L
        /** How long a requested Settings page may leave the previous app in front. Used only while it does. */
        private const val ARRIVAL_MS = 3_000L
        /** How long one Back may take to show the window behind it. */
        private const val BACK_MS = 900L
        private const val FOCUS_MS = 250L
        /** How long results or a route may take to show one of the words asked for. */
        private const val RESULTS_MS = 1_800L
        /** YouTube on a slow connection. */
        private const val LIST_MS = 3_000L
        /** A `scroll to` that only uses what the page already holds. No model can write it. */
        internal const val LOADED = "loaded"
        /** A scroll of the list in its target straight to item [Command.ms]. No model can write it either. */
        internal const val POSITION = "position"
        /** How long a list may take to show the item it was sent to. */
        private const val JUMP_MS = 700L
        /** The model answers a hint within this time, or it belongs to an older request. */
        private const val POINTED_MS = 60_000L
        /** How long a list that shows a spinner may take to go on. */
        private const val LOAD_MS = 1_200L
        internal const val LOCKED = "Ask the user to unlock the phone."
        internal const val CLOCK_REFUSED = "the clock app does not accept this: set it by hand in the Clock app"
        internal const val PROMPT_START = "Permission request pending."
        private const val PROMPT_PENDING = "$PROMPT_START Ask the user to respond, then inspect the screen."
        private const val HIDDEN_ADVICE = "Android hides the window in front from Jusvoq, " +
            "so it is probably that request. Ask the user to respond on the phone, then inspect the screen."
        private const val PROMPT_HIDDEN = "$PROMPT_START $HIDDEN_ADVICE"
        @Volatile var instance: PhoneControl? = null
            private set
    }
}
