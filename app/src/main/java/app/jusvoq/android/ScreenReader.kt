package app.jusvoq.android

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo

class Element(val id: Int, val node: AccessibilityNodeInfo, val label: String, val box: Rect, val line: String)

class Snapshot(val app: String, val elements: List<Element>, val texts: String, val note: String) {
    /** Android hides permission dialogs and some secure screens from control apps. */
    val hidden get() = app.isEmpty()

    fun describe(): String = buildString {
        append("app: ").append(app).append('\n')
        if (note.isNotEmpty()) append(note).append('\n')
        elements.forEach { append(it.line).append('\n') }
        if (hidden) append("(Private or hidden screen. Ask the user to switch apps or unlock. Do not guess coordinates.)")
        else if (elements.isEmpty()) append("(no readable elements: use the picture and X Y; the user is asked to approve presses on hidden windows)\n")
    }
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

    @Synchronized
    fun element(id: Int): Element? = recent.firstNotNullOfOrNull { s -> s.elements.find { it.id == id } }

    /** [keep] only for snapshots shown to the model; internal looks must not push those out. */
    @Synchronized
    fun read(keep: Boolean = false): Snapshot {
        if (service.isLocked()) return Snapshot("", emptyList(), "", "Locked")
        val (w, h) = service.screenSize()
        val out = ArrayList<Element>()
        val texts = StringBuilder()
        var app = ""
        var keyboard = false
        for (win in service.windows) { // front to back
            if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { keyboard = true; continue }
            val r = Rect().also(win::getBoundsInScreen)
            // Skip the status and navigation bars; keep the shade and dialogs.
            if (win.type == AccessibilityWindowInfo.TYPE_SYSTEM && r.height() < h / 8) continue
            val root = win.root ?: continue
            if (root.packageName == service.packageName) {
                if (win.isActive) return Snapshot("", emptyList(), "", "Jusvoq is open. Open the requested app first.")
                continue
            }
            if (app.isEmpty() || win.isActive) app = root.packageName?.toString().orEmpty()
            walk(root, false, w, h, out, texts, 0)
            if (out.size >= MAX) break
        }
        val note = listOfNotNull(
            "keyboard is open".takeIf { keyboard },
            "phone is LOCKED: the user must unlock it".takeIf { service.isLocked() },
        ).joinToString("; ")
        val snap = Snapshot(app, out, texts.toString(), note)
        if (keep) {
            recent.addFirst(snap)
            while (recent.size > 3) recent.removeLast()
        }
        return snap
    }

    private fun walk(
        n: AccessibilityNodeInfo, covered: Boolean, w: Int, h: Int,
        out: MutableList<Element>, texts: StringBuilder, depth: Int,
    ) {
        if (out.size >= MAX || depth > 60 || !n.isVisibleToUser) return
        val actionable = n.isClickable || n.isEditable || n.isCheckable || n.isLongClickable
        val own = ownLabel(n)
        if (own.isNotEmpty() && texts.length < 6000) texts.append(own).append('\n')
        // Text inside a clickable row is already part of that row's label.
        if (actionable || n.isScrollable || (own.isNotEmpty() && !covered)) {
            val box = Rect().also(n::getBoundsInScreen)
            val label = if (n.isClickable || n.isLongClickable) fullLabel(n) else own
            val inside = box.centerX() in 0 until w && box.centerY() in 0 until h
            if (!box.isEmpty && inside && (label.isNotEmpty() || actionable || n.isScrollable)) {
                val id = ids.getOrPut(n to if (n.isEditable) "" else label) { nextId++ }
                out += Element(id, n, label, box, line(id, n, label, box, w, h))
            }
        }
        for (i in 0 until n.childCount) {
            if (out.size >= MAX) break
            n.getChild(i)?.let { walk(it, covered || n.isClickable, w, h, out, texts, depth + 1) }
        }
    }

    private fun line(id: Int, n: AccessibilityNodeInfo, label: String, b: Rect, w: Int, h: Int): String {
        val kind = when {
            n.isPassword -> "password-field"
            n.isEditable -> "field"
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
        }
        val text = label.replace('\n', ' ').take(140)
        // A list rarely has a name of its own: its first items tell which one it is.
        val inside = if (kind != "sideways-list") "" else (0 until minOf(n.childCount, 6)).mapNotNull { n.getChild(it) }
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

        fun fullLabel(n: AccessibilityNodeInfo): String {
            val parts = LinkedHashSet<String>()
            fun add(x: AccessibilityNodeInfo, depth: Int) {
                if (parts.sumOf { it.length } > 140 || depth > 8) return
                ownLabel(x).takeIf { it.isNotEmpty() }?.let(parts::add)
                for (i in 0 until x.childCount) {
                    val c = x.getChild(i) ?: continue
                    if (c.isVisibleToUser && !c.isClickable) add(c, depth + 1)
                }
            }
            add(n, 0)
            return parts.joinToString(" · ")
        }
    }
}
