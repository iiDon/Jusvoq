package app.jusvoq.android

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo

/**
 * [label]: its own words, the way everything on the screen is looked up. [name]: without any, what its row or label calls it, and
 * [about] all that this row says. [control]: a switch or slider, so [name] says what it changes. [shared]: the row can be pressed too.
 */
class Element internal constructor(
    val id: Int, val node: AccessibilityNodeInfo, val label: String, val box: Rect, val line: String,
    val name: String = "", private val about: String = "", val control: Boolean = false, val shared: Boolean = false,
    private val hint: String = "",
    /** False when its line would only repeat or decorate another one. */
    val shown: Boolean = true,
    private val more: More = More(),
) {
    /** [field], [listed]: see [ScreenText.Called]. [on]: the state of a switch, null when partly on or none. [level]: a slider, in percent. */
    internal class More(val field: String = "", val listed: Boolean = false, val on: Boolean? = null, val level: Int? = null, val tab: WayScreen.Tab? = null, val item: Listed.Item? = null,
        val reading: RowReading? = null)

    val field get() = more.field
    val on get() = more.on
    val level get() = more.level
    internal val tab get() = more.tab
    internal val item get() = more.item
    internal val searching get() = PageSearch.Thing(more.field.ifEmpty { label.ifEmpty { name } }, hint, node.isEditable && !node.isPassword, node.isClickable, more.listed)

    /** What to call it in front of the user. */
    val title get() = label.ifEmpty { name }.ifEmpty { hint }

    /** What its title may be: two when its first part may only be the heading of a group, see [RowHeadings]. */
    internal val titles get() = more.reading?.titles ?: listOf(Titles.of(title))
    /** [title] without such a heading. While nobody can tell, it is one long name that no other row has. */
    internal val own get() = more.reading?.run { if (other == null) text else label.replace(" · ", " ") } ?: title

    val names get() = names(label, name, about, control, hint)

    internal val called get() = ScreenText.Called(label, if (control) name else "", shared, node.isClickable || node.isEditable, control, more.field, more.listed, more.reading?.titles ?: listOf(Titles.of(label)))

    fun at(box: Rect) = Element(id, node, label, box, line, name, about, control, shared, hint, shown, more)

    /** [node] still is what this element was: the same words, or the same row around it. [strict]: the whole row. */
    internal fun same(screenHeight: Int, strict: Boolean = false): Boolean {
        if (ScreenReader.elementLabel(node) != label) return false
        if (label.isNotEmpty() || name.isEmpty()) return true
        val now = ScreenText.borrowed(NodeItem(node), screenHeight)
        return now?.title == name && (!strict || now.about == about)
    }

    companion object {
        /** Everything that can make an element sensitive. The first one is empty when nothing says what it does. */
        internal fun names(label: String, name: String, about: String, control: Boolean, hint: String): List<String> = when {
            label.isNotEmpty() -> listOf(label)
            control && name.isNotEmpty() -> listOf(name, about)
            else -> listOf("") + listOf(name, about, hint).filter { it.isNotEmpty() }
        }
    }
}

class Snapshot(
    app: String, elements: List<Element>, texts: String, val note: String,
    private val missingRoot: Boolean = false,
    /** Something here has no words, so the list alone does not show the whole screen. */
    private val gaps: Boolean = false,
    /** The title of the page, when no line has it. */
    internal val page: String = "",
    /** What the page is called, also when a line has it. The next visit to the same page has the same one. */
    internal val proof: String = "",
    /** See [ScreenText.view]. */
    internal val view: String = "",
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
        if (page.isNotEmpty() && !hidden) append("page: ").append(page).append('\n')
        if (note.isNotEmpty()) append(note).append('\n')
        elements.forEach { if (it.shown) append(it.line).append('\n') }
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
        val page = ScreenText(w, h)
        var app = ""
        var keyboard = false
        val epoch = service.privateEpoch
        var active: ActiveWindowProof? = null
        var window = ""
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
            if (win.isActive) window = win.title?.toString().orEmpty()
            page.add(NodeItem(root), if (win.isFocused) r.area() else null)
            if (page.full) break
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
        return remember(snapshot(app, page, note, window), session, keep)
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
        if (Build.VERSION.SDK_INT >= 37 && !window.refresh()) return missing
        if (!window.isActive || !window.isFocused || window.type != AccessibilityWindowInfo.TYPE_APPLICATION ||
            window.id != root.windowId || root.windowId < 0 || !root.isVisibleToUser ||
            (Build.VERSION.SDK_INT >= 33 && window.displayId != android.view.Display.DEFAULT_DISPLAY)
        ) return missing
        val page = ScreenText(w, h)
        page.add(NodeItem(root))
        val current = service.rootInActiveWindow
        if (current == null || !proof.matches(current.windowId, current.packageName?.toString(), service.privateEpoch) ||
            service.isLocked() || !Call.active || session !== Call.access
        ) return hidden("", missingRoot = true)
        if (BuildConfig.DEBUG && CallService.traceRootMiss(session)) {
            android.util.Log.d("JusvoqRoot", "active_recovered")
        }
        return remember(snapshot(owner, page, "", window.title?.toString().orEmpty()), session, keep)
    }

    private fun snapshot(app: String, page: ScreenText, note: String, window: String): Snapshot {
        val title = page.finish()
        val tabs = page.tabs()
        val readings = page.readings()
        val elements = page.rows.map { row ->
            val node = (row.node as NodeItem).node
            val name = row.name?.title.orEmpty()
            // A recycled row gives its switch another name, and so another number.
            val id = ids.getOrPut(node to if (node.isEditable) "" else row.label.ifEmpty { name }) { nextId++ }
            Element(id, node, row.label, row.node.area.rect(), page.line(id, row), name, row.name?.about.orEmpty(), row.control,
                row.name?.shared == true, ScreenText.hintWords(row.hint), row.shown,
                Element.More(row.field, row.listed, row.toggle?.takeIf { !it.partly }?.checked, row.node.percent, tabs[row], row.item, readings[row]))
        }
        return Snapshot(app, elements, page.texts.toString(), note, gaps = page.gaps(), page = title, proof = page.name(window), view = page.view)
    }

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
                    if (--budget < 0 || rows.size >= ScreenText.MAX) break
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
    fun fingerprint(): Int? = print()?.hash

    /** The same with a number for each element, so that one moving part does not hide that the rest is still. */
    internal fun print(): Print? {
        if (Call.access.readOnly || service.isLocked()) return null
        val root = service.rootInActiveWindow ?: return null
        if (root.packageName == service.packageName) return null
        val parts = ArrayList<Int>()
        val controls = HashSet<Int>()
        var named = false
        var budget = 500
        val box = Rect()
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (--budget < 0 || depth > 60 || !n.isVisibleToUser) return
            val label = ownLabel(n)
            if (label.isNotEmpty()) named = true
            val control = n.isClickable || n.isEditable || n.isScrollable
            if (label.isNotEmpty() || control) {
                n.getBoundsInScreen(box)
                @Suppress("DEPRECATION")
                val state = (if (n.isChecked) 1 else 0) + (if (n.isSelected) 2 else 0) + (if (n.isEnabled) 4 else 0)
                if (control) controls += parts.size
                parts += (label.hashCode() * 31 + box.hashCode()) * 31 + state
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        return if (named) Print(root.windowId, parts, controls) else null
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
            if (Build.VERSION.SDK_INT >= 33 && window.displayId != android.view.Display.DEFAULT_DISPLAY) return null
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

    companion object {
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

        /** The list itself says that it can only go back up. One that offers nothing may still move by a swipe. */
        fun atEnd(n: AccessibilityNodeInfo): Boolean {
            val can = n.actionList.map { it.id }
            return NativeActions.scroll("down", can) == null && NativeActions.scroll("up", can) != null
        }

        /** What a search by name compares. A switch answers to the name of its row only when nothing else there has that name. */
        internal fun names(all: List<Element>) = all.map { e ->
            e.label.ifEmpty { e.called.name.takeIf { name -> all.none { o -> o.label.isNotEmpty() && o.titles.any { Titles.key(it) == Titles.key(name) } } }.orEmpty() }
        }

        internal fun actions(n: AccessibilityNodeInfo) = n.actionList.map { NodeAction(it.id, it.label?.toString().orEmpty()) }

        fun lists(n: AccessibilityNodeInfo, action: Int) = n.actionList.any { it.id == action }

        fun isSlider(n: AccessibilityNodeInfo) =
            n.rangeInfo != null && !n.isPassword && lists(n, android.R.id.accessibilityActionSetProgress)

        fun ownLabel(n: AccessibilityNodeInfo): String = ScreenText.own(
            n.text?.toString()?.trim().orEmpty(), n.contentDescription?.toString()?.trim().orEmpty(), n.hintText?.toString()?.trim().orEmpty(), n.isPassword)

        fun elementLabel(node: AccessibilityNodeInfo): String = ScreenText.label(NodeItem(node))

        fun fullLabel(n: AccessibilityNodeInfo): String = ScreenText.full(NodeItem(n))
    }
}

private fun Rect.area() = Area(left, top, right, bottom)
private fun Area.rect() = Rect(left, top, right, bottom)

/** A node of Android's tree for [ScreenText]. Two of them are equal when Android says that it is the same node. */
internal class NodeItem(val node: AccessibilityNodeInfo, up: NodeItem? = null) : UiNode {
    private fun <T> once(read: () -> T) = lazy(LazyThreadSafetyMode.NONE, read)
    private fun CharSequence?.words() = this?.toString()?.trim().orEmpty()

    override val parent: UiNode? by once { up ?: node.parent?.let { NodeItem(it) } }
    override val count = node.childCount
    private val held = arrayOfNulls<NodeItem>(count)
    override fun child(i: Int): UiNode? = held[i] ?: node.getChild(i)?.let { NodeItem(it, this) }?.also { held[i] = it }
    override val area by once { Rect().also(node::getBoundsInScreen).area() }
    override val kind get() = node.className?.toString().orEmpty()
    override val visible get() = node.isVisibleToUser
    override val clickable get() = node.isClickable
    override val longClickable get() = node.isLongClickable
    override val checkable get() = node.isCheckable
    @Suppress("DEPRECATION") // its replacement needs a newer Android than ours
    override val checked get() = node.isChecked
    override val partly get() = Build.VERSION.SDK_INT >= 36 && node.checked == AccessibilityNodeInfo.CHECKED_STATE_PARTIAL
    override val editable get() = node.isEditable
    override val scrollable get() = node.isScrollable
    override val enabled get() = node.isEnabled
    override val selected get() = node.isSelected
    override val focused get() = node.isFocused
    override val password get() = node.isPassword
    override val heading get() = node.isHeading
    override val important get() = node.isImportantForAccessibility
    override val text by once { node.text.words() }
    override val desc by once { node.contentDescription.words() }
    override val hint by once { node.hintText.words() }
    override val showsHint get() = node.isShowingHintText
    override val state get() = node.stateDescription.words()
    override val tooltip get() = node.tooltipText.words()
    override val error get() = node.error.words()
    override val pane get() = node.paneTitle.words()
    override val viewId get() = node.viewIdResourceName.orEmpty()
    override val expanded get() = if (Build.VERSION.SDK_INT < 36) null else when (node.expandedState) {
        AccessibilityNodeInfo.EXPANDED_STATE_COLLAPSED -> false
        AccessibilityNodeInfo.EXPANDED_STATE_FULL, AccessibilityNodeInfo.EXPANDED_STATE_PARTIAL -> true
        else -> null
    }
    override val percent by once { if (ScreenReader.isSlider(node)) node.rangeInfo?.let { NativeActions.percent(it.current, it.min, it.max) } else null }
    @Suppress("DEPRECATION") // likewise
    override val labeledBy get() = node.labeledBy?.takeIf(::near)?.let { NodeItem(it) }
    override val labelFor by once { node.labelFor?.let { NodeItem(it) } }
    /** Only words of the same window count as a label. */
    private fun near(other: AccessibilityNodeInfo) = other.windowId == node.windowId && other.packageName == node.packageName
    override val actions get() = ScreenReader.actions(node)
    override val sideways by once { ScreenReader.sideways(node) }
    override val collection get() = node.collectionInfo != null
    override val total get() = node.collectionInfo?.let { if (sideways) it.columnCount else it.rowCount } ?: 0
    override val position get() = node.collectionItemInfo?.let { if ((parent as? NodeItem)?.sideways == true) it.columnIndex else it.rowIndex }?.takeIf { it >= 0 }

    override fun equals(other: Any?) = other is NodeItem && other.node == node
    override fun hashCode() = node.hashCode()
}
