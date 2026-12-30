package app.jusvoq.android

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo

class Element(val id: Int, val node: AccessibilityNodeInfo, val label: String, val box: Rect, val line: String)

class Snapshot(
    app: String, elements: List<Element>, texts: String, val note: String,
    private val missingRoot: Boolean = false,
    /** Something here has no words, so the list alone does not show the whole screen. */
    private val gaps: Boolean = false,
) {
    val app = app.ifBlank { "" }
    val elements = if (this.app.isEmpty()) emptyList() else elements
    val texts = if (this.app.isEmpty()) "" else texts

    /** Android hides permission dialogs and some secure screens from control apps. */
    val hidden get() = app.isEmpty()

    // Navigation can finish before Android exposes the destination root. Explicit privacy
    // refusals and normal screen requests must still return immediately.
    internal fun readyForResponse(afterNavigation: Boolean): Boolean =
        if (hidden) !(afterNavigation && missingRoot) else elements.any { it.label.isNotEmpty() }

    fun describe(): String = buildString {
        append("app: ").append(app).append('\n')
        if (note.isNotEmpty()) append(note).append('\n')
        elements.forEach { append(it.line).append('\n') }
        if (gaps && !hidden && elements.isNotEmpty()) append(PictureRule.GAPS).append('\n')
        if (hidden) append("(Private or hidden screen. Ask the user to switch apps or unlock. Do not guess coordinates.)")
        else if (elements.isEmpty()) append("(no readable elements: use the picture and X Y; the user is asked to approve presses on hidden windows)\n")
    }
}

/** A package name alone cannot distinguish two activities in the same app. */
internal data class ActiveWindowProof(val id: Int, val owner: String, val epoch: Any) {
    fun matches(windowId: Int, packageName: String?, currentEpoch: Any): Boolean =
        id >= 0 && id == windowId && owner.isNotBlank() && owner == packageName && epoch === currentEpoch
}

/** Turns the accessibility tree into a short numbered list the model can act on. */
class ScreenReader(private val service: PhoneControl) {
    // The same thing keeps its number from one look to the next, so a plan made a moment ago still fits.
    // A row that now shows something else counts as new, so an old number can never hit it.
    private var nextId = 1
    private val ids = object : LinkedHashMap<Pair<AccessibilityNodeInfo, String>, Int>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<AccessibilityNodeInfo, String>, Int>) = size > 1500
    }
    private val recent = ArrayDeque<Snapshot>()
    /** Whether [walk] met something large that only a picture can show. */
    private var drawn = false

    private fun hidden(note: String, missingRoot: Boolean = false): Snapshot {
        recent.clear()
        ids.clear()
        return Snapshot("", emptyList(), "", note, missingRoot)
    }

    @Synchronized
    fun element(id: Int): Element? = if (Call.access.readOnly) null else recent.firstNotNullOfOrNull { s -> s.elements.find { it.id == id } }

    /** The last screens the model was given, newest first. */
    @Synchronized
    internal fun shown(): List<Snapshot> = if (Call.access.readOnly) emptyList() else recent.toList()

    /** [keep] only for snapshots shown to the model; internal looks must not push those out. */
    @Synchronized
    fun read(keep: Boolean = false, afterNavigation: Boolean = false): Snapshot {
        val session = Call.access
        if (session.readOnly) {
            recent.clear()
            ids.clear()
        }
        session.restrictedPackage?.let { return readSelected(it, session) }
        if (service.isLocked()) return hidden("Locked")
        val (w, h) = service.screenSize()
        val out = ArrayList<Element>()
        val texts = StringBuilder()
        var app = ""
        var keyboard = false
        val epoch = service.privateEpoch
        var active: ActiveWindowProof? = null
        drawn = false
        val windows = service.windows
        for (win in windows) { // front to back
            if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { keyboard = true; continue }
            val r = Rect().also(win::getBoundsInScreen)
            // Skip the status and navigation bars; keep the shade and dialogs.
            if (win.type == AccessibilityWindowInfo.TYPE_SYSTEM && r.height() < h / 8) continue
            val root = win.root
            val owner = root?.packageName?.toString()
            if (root == null || owner.isNullOrBlank()) {
                if (win.isActive) {
                    if (BuildConfig.DEBUG && CallService.traceRootMiss(session) && !service.isLocked()) {
                        android.util.Log.d("JusvoqRoot", if (root == null) "active_null" else "active_unowned")
                    }
                    if (root == null && win.type == AccessibilityWindowInfo.TYPE_APPLICATION && win.isFocused &&
                        windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                    ) return recoverActive(session, keep, w, h)
                    return hidden("", missingRoot = root == null)
                }
                continue
            }
            if (owner == service.packageName) {
                if (win.isActive) return hidden("Jusvoq is open. Open the requested app first.")
                continue
            }
            if (afterNavigation && win.type == AccessibilityWindowInfo.TYPE_APPLICATION && !keyboard) {
                // Two activities can share a package and overlap while one is leaving.
                if (!win.isActive || !win.isFocused) continue
                active = ActiveWindowProof(win.id, owner, epoch)
            }
            if (app.isEmpty() || win.isActive) app = owner
            walk(root, false, w, h, out, texts, 0)
            if (out.size >= MAX) break
        }
        if (active != null) {
            val current = service.rootInActiveWindow
            if (current == null || !active.matches(current.windowId, current.packageName?.toString(), service.privateEpoch)) {
                return hidden("", missingRoot = true)
            }
        }
        // A lock or session change during traversal invalidates every row already collected.
        if (service.isLocked()) return hidden("Locked")
        if (session !== Call.access) return hidden("Session changed")
        val note = if (keyboard) "keyboard is open" else ""
        if (app.isEmpty()) {
            // Classify the existing window list. A second root lookup can change the next observation.
            if (BuildConfig.DEBUG && !keyboard && CallService.traceRootMiss(session)) {
                val reason = when {
                    windows.isEmpty() -> "no_windows"
                    windows.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } -> "no_app_windows"
                    else -> "no_candidate"
                }
                android.util.Log.d("JusvoqRoot", reason)
            }
            if (!keyboard && windows.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }) {
                return recoverActive(session, keep, w, h)
            }
            return hidden(note, missingRoot = !keyboard)
        }
        return remember(Snapshot(app, out, texts.toString(), note, gaps = gaps(out)), session, keep)
    }

    // Window enumeration and ACTIVE_WINDOW_ID can straddle a transition. Never merge rows
    // from the outgoing list with the current root or use that list as proof of ownership.
    private fun recoverActive(session: SessionAccess, keep: Boolean, w: Int, h: Int): Snapshot {
        val missing = hidden("", missingRoot = true)
        if (session.readOnly || !Call.active || session !== Call.access || service.isLocked()) return missing
        val epoch = service.privateEpoch
        val root = service.rootInActiveWindow ?: return missing
        val owner = root.packageName?.toString()
        if (owner.isNullOrBlank() || owner == service.packageName || isController(owner)) return hidden("")
        if (root.isPassword) return hidden("")
        val proof = ActiveWindowProof(root.windowId, owner, epoch)
        val window = root.window ?: return missing
        if (android.os.Build.VERSION.SDK_INT >= 37 && !window.refresh()) return missing
        if (!window.isActive || !window.isFocused || window.type != AccessibilityWindowInfo.TYPE_APPLICATION ||
            window.id != root.windowId || root.windowId < 0 || !root.isVisibleToUser ||
            (android.os.Build.VERSION.SDK_INT >= 33 && window.displayId != android.view.Display.DEFAULT_DISPLAY)
        ) return missing
        val rows = ArrayList<Element>()
        val texts = StringBuilder()
        drawn = false
        walk(root, false, w, h, rows, texts, 0)
        val current = service.rootInActiveWindow
        if (current == null || !proof.matches(current.windowId, current.packageName?.toString(), service.privateEpoch) ||
            service.isLocked() || !Call.active || session !== Call.access
        ) return hidden("", missingRoot = true)
        if (BuildConfig.DEBUG && CallService.traceRootMiss(session)) {
            android.util.Log.d("JusvoqRoot", "active_recovered")
        }
        return remember(Snapshot(owner, rows, texts.toString(), "", gaps = gaps(rows)), session, keep)
    }

    private fun gaps(rows: List<Element>) = PictureRule.gaps(rows.map {
        PictureRule.Part(it.label, it.node.isClickable && !it.node.isEditable && !it.node.isScrollable,
            it.box.left, it.box.top, it.box.right, it.box.bottom)
    }, drawn)

    private fun remember(snap: Snapshot, session: SessionAccess, keep: Boolean): Snapshot {
        if (session.preview) ids.clear()
        if (keep && !session.preview) {
            recent.addFirst(snap)
            while (recent.size > 3) recent.removeLast()
        }
        return snap
    }

    /** Text-only private sessions never share the normal node cache. Check every
     * child before reading its own label, including embedded accessibility trees.
     */
    private fun readSelected(target: String, session: SessionAccess): Snapshot {
        val hidden = Snapshot("", emptyList(), "", "Selected app unavailable")
        val epoch = service.privateEpoch
        val started = Call.state.value.startedAt
        fun valid() = Call.active && Call.access === session &&
            Call.state.value.startedAt == started && epoch === service.privateEpoch
        return try {
            if (!valid()) return hidden
            val root = selectedRoot(target) ?: return hidden
            val rows = mutableListOf<Element>()
            val (w, h) = service.screenSize()
            var budget = 1000
            fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
                if (!valid() || node.packageName?.toString() != target || node.windowId != root.windowId) return false
                if (!node.isVisibleToUser || node.isPassword || depth > 60) return true
                val box = Rect().also(node::getBoundsInScreen)
                val label = ownLabel(node).take(140)
                if (label.isNotBlank() && box.intersects(0, 0, w, h)) {
                    val index = rows.size + 1
                    rows.add(Element(index, node, label, box, "#$index " + label.replace('\n', ' ')))
                }
                for (i in 0 until node.childCount) {
                    if (--budget < 0 || rows.size >= MAX) break
                    val child = node.getChild(i) ?: continue
                    if (!visit(child, depth + 1)) return false
                }
                return true
            }
            if (!visit(root, 0) || selectedRoot(target)?.windowId != root.windowId || !valid()) hidden
            else Snapshot(target, rows, rows.joinToString("\n") { it.label }, "Read-only text")
        } catch (_: RuntimeException) {
            hidden
        }
    }

    /**
     * A number that changes when the active window's visible elements do, or null while it shows nothing readable.
     * Unlike [read], it keeps no text and never touches the element numbers, so it is safe during a transition.
     */
    fun fingerprint(): Int? {
        if (Call.access.readOnly || service.isLocked()) return null
        val root = service.rootInActiveWindow ?: return null
        if (root.packageName == service.packageName) return null
        var hash = root.windowId
        var named = false
        var budget = 500
        val box = Rect()
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (--budget < 0 || depth > 60 || !n.isVisibleToUser) return
            val label = ownLabel(n)
            if (label.isNotEmpty()) named = true
            if (label.isNotEmpty() || n.isClickable || n.isEditable || n.isScrollable) {
                n.getBoundsInScreen(box)
                @Suppress("DEPRECATION")
                val state = (if (n.isChecked) 1 else 0) + (if (n.isSelected) 2 else 0) + (if (n.isEnabled) 4 else 0)
                hash = ((hash * 31 + label.hashCode()) * 31 + box.hashCode()) * 31 + state
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        return hash.takeIf { named }
    }

    /**
     * The one thing with this exact name that the page in front holds outside the visible part of a list, or null.
     * Lists that move sideways are left alone: their other pages can be other tabs.
     */
    fun offScreen(name: String): Element? {
        if (Call.access.readOnly || service.isLocked()) return null
        val root = service.rootInActiveWindow ?: return null
        if (root.packageName == service.packageName || isController(root.packageName)) return null
        val key = Rules.norm(name)
        if (key.isEmpty()) return null
        val found = ArrayList<Element>()
        var budget = 700
        fun visit(n: AccessibilityNodeInfo, inList: Boolean, depth: Int) {
            if (--budget < 0 || depth > 60 || found.size > 1 || n.isScrollable && sideways(n)) return
            val seen = n.isVisibleToUser
            if (inList && !seen && !n.isPassword && lists(n, android.R.id.accessibilityActionShowOnScreen)) {
                val label = ownLabel(n)
                if (Rules.norm(label) == key) {
                    found += Element(0, n, label, Rect(), "")
                    return
                }
            }
            val list = if (n.isScrollable) seen else inList
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, list, depth + 1) }
        }
        visit(root, false, 0)
        // An unfinished search cannot promise that the name is the only one.
        return found.singleOrNull()?.takeIf { budget >= 0 }
    }

    private fun selectedRoot(target: String): AccessibilityNodeInfo? {
        val (w, h) = service.screenSize()
        val windows = service.windows
        // Android may expose a separate microphone indicator inside the status bar.
        // Only accept a corner window confined to the same verified System UI strip.
        val bar = windows.firstNotNullOfOrNull { window ->
            if (window.type != AccessibilityWindowInfo.TYPE_SYSTEM) return@firstNotNullOfOrNull null
            Rect().also(window::getBoundsInScreen).takeIf {
                it.top == 0 && it.left == 0 && it.right == w && it.height() in 1 until h / 8 &&
                    window.root?.packageName == "com.android.systemui"
            }
        }
        val scopes = windows.map { window ->
            if (android.os.Build.VERSION.SDK_INT >= 33 && window.displayId != android.view.Display.DEFAULT_DISPLAY) return null
            val root = window.root ?: return null
            if (root.windowId != window.id) return null
            val box = Rect().also(window::getBoundsInScreen)
            val indicator = bar != null && bar.contains(box) && box.height() == bar.height() &&
                box.width() <= bar.height() * 2 && (box.left == 0 || box.right == w)
            val edge = indicator || (box.width() == w && box.height() < h / 8 && (box.top == 0 || box.bottom == h)) ||
                (box.height() == h && box.width() < w / 8 && (box.left == 0 || box.right == w))
            val kind = when (window.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> WindowScope.Kind.Application
                AccessibilityWindowInfo.TYPE_SYSTEM -> WindowScope.Kind.System
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowScope.Kind.AccessibilityOverlay
                else -> WindowScope.Kind.Other
            }
            WindowScope(window.id, root.packageName?.toString(), kind, window.isActive, window.isFocused,
                !window.isInPictureInPictureMode && box.contains(w / 10, h / 10, w * 9 / 10, h * 9 / 10), edge)
        }
        val id = WindowScope.selected(target, service.packageName, service.isLocked(), scopes) ?: return null
        return service.rootInActiveWindow?.takeIf { it.windowId == id && it.packageName?.toString() == target }
    }


    private fun walk(
        n: AccessibilityNodeInfo, covered: Boolean, w: Int, h: Int,
        out: MutableList<Element>, texts: StringBuilder, depth: Int,
    ) {
        if (out.size >= MAX || depth > 60 || !n.isVisibleToUser) return
        val actionable = n.isClickable || n.isEditable || n.isCheckable || n.isLongClickable
        val own = ownLabel(n)
        if (own.isNotEmpty() && texts.length < 6000) texts.append(own).append('\n')
        if (!drawn) {
            val part = Rect().also(n::getBoundsInScreen)
            if (part.intersect(0, 0, w, h)) drawn = PictureRule.drawn(n.className?.toString().orEmpty(), own,
                n.isImportantForAccessibility && n.childCount == 0 && !n.isScrollable, part.width().toFloat() * part.height() / (w.toFloat() * h))
        }
        // Text inside a clickable row is already part of that row's label.
        // A slider is rarely clickable or named itself, and nothing else would list it.
        if (actionable || n.isScrollable || isSlider(n) || (own.isNotEmpty() && !covered)) {
            val box = Rect().also(n::getBoundsInScreen)
            val inside = box.centerX() in 0 until w && box.centerY() in 0 until h
            if (!box.isEmpty && inside) {
                val label = elementLabel(n, own)
                val id = ids.getOrPut(n to if (n.isEditable) "" else label) { nextId++ }
                out += Element(id, n, label, box, line(id, n, label, box, w, h))
            }
        }
        // Chrome makes a whole page clickable. Only a row's label can hold all the text inside it.
        val row = n.isClickable && Rect().also(n::getBoundsInScreen).let { it.width().toLong() * it.height() * 2 < w.toLong() * h }
        for (i in 0 until n.childCount) {
            if (out.size >= MAX) break
            n.getChild(i)?.let { walk(it, covered || row, w, h, out, texts, depth + 1) }
        }
    }

    private fun line(id: Int, n: AccessibilityNodeInfo, label: String, b: Rect, w: Int, h: Int): String {
        val kind = when {
            n.isPassword -> "password-field"
            n.isEditable -> "field"
            isSlider(n) -> "slider"
            n.isCheckable -> "switch"
            n.isClickable -> "button"
            n.isScrollable -> if (sideways(n)) "sideways-list" else "list"
            else -> "text"
        }
        val state = buildString {
            @Suppress("DEPRECATION")
            if (n.isCheckable) append(if (n.isChecked) " on" else " off")
            if (n.isSelected) append(" selected")
            if (n.isFocused && n.isEditable) append(" focused")
            if (!n.isEnabled) append(" disabled")
            if (isSlider(n)) n.rangeInfo?.let { append(" ${NativeActions.percent(it.current, it.min, it.max)}%") }
            if (n.isEnabled && !n.isPassword) append(NativeActions.describe(actions(n)))
        }
        val text = (if (kind == "slider") sliderName(n) else label).replace('\n', ' ').take(140)
        // A list rarely has a name of its own: its first items tell which one it is.
        val inside = if (kind != "sideways-list") "" else (0 until minOf(n.childCount, 6)).asSequence().mapNotNull { n.getChild(it) }
            .map { fullLabel(it).substringBefore(" · ").take(24) }.filter { it.isNotEmpty() }.take(3)
            .joinToString(", ").let { if (it.isEmpty()) "" else " with: $it ..." }
        return "#$id $kind \"$text\"$state$inside (${b.centerX() * 1000 / w} ${b.centerY() * 1000 / h})"
    }

    companion object {
        private const val MAX = 130

        /** A row that moves left and right (stories, chips, carousels, pages). */
        fun sideways(n: AccessibilityNodeInfo): Boolean {
            val can = n.actionList.map { it.id }
            val flat = AccessibilityAction.ACTION_SCROLL_LEFT.id in can || AccessibilityAction.ACTION_SCROLL_RIGHT.id in can
            val tall = AccessibilityAction.ACTION_SCROLL_UP.id in can || AccessibilityAction.ACTION_SCROLL_DOWN.id in can
            if (flat != tall) return flat
            n.collectionInfo?.let {
                if (it.rowCount == 1 && it.columnCount > 1) return true
                if (it.columnCount == 1 && it.rowCount > 1) return false
            }
            val kind = n.className?.toString().orEmpty()
            if ("HorizontalScrollView" in kind || "ViewPager" in kind) return true
            val b = Rect().also(n::getBoundsInScreen)
            return b.width() > b.height() * 2.5f
        }

        internal fun actions(n: AccessibilityNodeInfo) = n.actionList.map { NodeAction(it.id, it.label?.toString().orEmpty()) }

        fun lists(n: AccessibilityNodeInfo, action: Int) = n.actionList.any { it.id == action }

        fun isSlider(n: AccessibilityNodeInfo) =
            n.rangeInfo != null && !n.isPassword && lists(n, android.R.id.accessibilityActionSetProgress)

        /**
         * A slider without words of its own goes by its label, or by the words around it. Only shown and checked, never
         * used as its label: then a search for those words would match both the text and the slider.
         */
        @Suppress("DEPRECATION") // its replacement needs a newer Android than ours
        fun sliderName(n: AccessibilityNodeInfo): String = elementLabel(n).ifEmpty { null }
            ?: n.labeledBy?.let(::ownLabel)?.ifEmpty { null }
                ?: generateSequence(n.parent) { it.parent }.take(2).map { fullLabel(it) }.firstOrNull { it.isNotEmpty() }?.take(140).orEmpty()

        fun ownLabel(n: AccessibilityNodeInfo): String {
            if (n.isPassword) return n.hintText?.toString() ?: "password"
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            return when {
                text.isNotEmpty() && desc.isNotEmpty() && !desc.contains(text) -> "$desc: $text"
                desc.isNotEmpty() -> desc
                text.isNotEmpty() -> text
                else -> n.hintText?.toString()?.trim().orEmpty()
            }
        }

        fun elementLabel(node: AccessibilityNodeInfo, own: String = ownLabel(node)): String =
            if (node.isClickable || node.isLongClickable) fullLabel(node, own) else own

        fun fullLabel(n: AccessibilityNodeInfo, own: String = ownLabel(n)): String {
            if (n.childCount == 0) return own
            val parts = LinkedHashSet<String>()
            var length = 0
            fun add(x: AccessibilityNodeInfo, depth: Int, label: String) {
                if (label.isNotEmpty() && parts.add(label)) length += label.length
                if (depth == 8) return
                for (i in 0 until x.childCount) {
                    // Keep the complete part that crossed the limit, but fetch no more children.
                    if (length > 140) break
                    val c = x.getChild(i) ?: continue
                    if (c.isVisibleToUser && !c.isClickable) add(c, depth + 1, ownLabel(c))
                }
            }
            add(n, 0, own)
            return parts.joinToString(" · ")
        }
    }
}
