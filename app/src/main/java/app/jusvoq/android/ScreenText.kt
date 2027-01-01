package app.jusvoq.android

/** A rectangle in screen pixels. */
internal data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
    val size get() = width.toLong() * height
    fun has(x: Int, y: Int) = x in left until right && y in top until bottom
}

/** One node of the accessibility tree without Android types. Values are read only when something asks for them. */
internal interface UiNode {
    val parent: UiNode?
    val count: Int
    fun child(i: Int): UiNode?
    val area: Area
    val kind: String // the class name
    val visible: Boolean
    val clickable: Boolean
    val longClickable: Boolean
    val checkable: Boolean
    val checked: Boolean
    /** A checkbox that stands for several others, of which only some are on. */
    val partly: Boolean
    val editable: Boolean
    val scrollable: Boolean
    val enabled: Boolean
    val selected: Boolean
    val focused: Boolean
    val password: Boolean
    val heading: Boolean
    val important: Boolean
    val text: String
    val desc: String
    val hint: String
    val showsHint: Boolean
    val state: String
    val tooltip: String
    val error: String
    val pane: String
    val viewId: String
    val expanded: Boolean?
    /** The value of a slider in percent, or null when this is none. */
    val percent: Int?
    val labeledBy: UiNode?
    val labelFor: UiNode?
    val actions: List<NodeAction>
    val sideways: Boolean
    /** A list that tells Android about its items, and how many it has in its own direction, or 0. */
    val collection: Boolean
    val total: Int
    /** The place of a list item in that direction from 0, or null when Android gives none. */
    val position: Int?
}

internal val UiNode.children: Sequence<UiNode> get() = (0 until count).asSequence().mapNotNull(::child)

/**
 * A name that a control without words gets from its label or from its row.
 * [about]: everything the row says, so a sensitive row makes its switch sensitive too.
 * [shared]: the row itself can be pressed under the same name and does something else.
 */
internal class Borrowed(val title: String, val about: String, val shared: Boolean, val source: UiNode?)

/** One line of the list. [toggle] holds the state: the element itself or the only switch inside its row. */
internal class Listed(val node: UiNode, val label: String, val name: Borrowed?, val toggle: UiNode?,
    /** Inside something that scrolls, where people, chats and files are. */
    val listed: Boolean = false,
    /** The item of a list this belongs to. */
    val item: Item? = null) {
    /** [nth]: which child of [list]. [position]: its place among all items from 0, or null when Android gives none. */
    class Item(val list: UiNode, val nth: Int, val position: Int?)

    /** False for a line that would only repeat or decorate another one. The element itself stays usable. */
    var shown = true
    /** It has a state of its own, so its row's name says what it changes. A plain button's row only says where it is. */
    val control = toggle != null || node.percent != null
    val hint = if (label.isEmpty() && name == null && !node.password) ScreenText.hint(node.viewId) else ""
    /** What a field is called, apart from the text in it. */
    val field = if (node.editable) (if (ScreenText.value(node).isEmpty()) label else ScreenText.described(node)).ifEmpty { name?.title.orEmpty() } else ""
}

/** Collects the lines of the screen, window by window from front to back. No Android calls, so it is unit tested. */
internal class ScreenText(private val w: Int, private val h: Int) {
    val rows = ArrayList<Listed>()
    val texts = StringBuilder()
    /** Something large that only a picture can show. */
    var drawn = false
        private set
    /** What the page in front calls itself. */
    var pane = ""
        private set
    private val front = ArrayList<Area>()
    private val large = ArrayList<String>()

    /** [modal]: the bounds of a window with the focus. What lies under it cannot be touched. */
    fun add(root: UiNode, modal: Area? = null) {
        val before = rows.size
        walk(root, false, null, 0, false)
        if (modal != null && rows.size > before) front += modal
    }

    val full get() = rows.size >= MAX

    private fun walk(n: UiNode, covered: Boolean, merged: UiNode?, depth: Int, listed: Boolean, item: Listed.Item? = null) {
        if (full || depth > 60) return
        if (!n.visible) {
            // Android 17's own sliders call themselves invisible, and only the thumb inside is not.
            if (n.kind.endsWith("SeekBar")) n.children.forEach { walk(it, covered, merged, depth + 1, listed, item) }
            return
        }
        val own = own(n)
        val box = n.area
        if (own.isNotEmpty() && texts.length < 6000) texts.append(own).append('\n')
        val under = front.any { it.has(box.x, box.y) }
        if (pane.isEmpty() && !under && !n.password) pane = n.pane
        if (!under && box.size * 2 >= w.toLong() * h) layout(n.viewId)?.let(large::add)
        if (!drawn && !under) {
            val seen = Area(maxOf(box.left, 0), maxOf(box.top, 0), minOf(box.right, w), minOf(box.bottom, h))
            if (seen.width > 0 && seen.height > 0) drawn = PictureRule.drawn(n.kind, own,
                n.important && n.count == 0 && !n.scrollable && !n.collection, seen.size.toFloat() / (w.toFloat() * h))
        }
        val row = n.clickable && box.size * 2 < w.toLong() * h
        val toggle = if (n.checkable) n else if (row) inner(n) else null
        // Text inside a clickable row is already part of that row's label.
        // A slider is rarely clickable or named itself, and nothing else would list it.
        if (n != merged && !under && (actionable(n) || n.scrollable || n.percent != null || own.isNotEmpty() && !covered) &&
            box.width > 0 && box.height > 0 && box.x in 0 until w && box.y in 0 until h) {
            val label = label(n, own)
            rows += Listed(n, label, if (label.isEmpty()) borrowed(n, h) else null, toggle, listed, item)
        }
        // Chrome makes a whole page clickable. Only a row's label can hold all the text inside it.
        val inside = toggle.takeIf { it != n } ?: merged
        val list = (n.scrollable || n.collection) && !n.sideways
        for ((i, c) in n.children.withIndex()) {
            if (full) break
            walk(c, covered || row, inside, depth + 1, listed || n.scrollable || n.collection, if (list) Listed.Item(n, i, c.position) else item)
        }
    }

    /** Decides which lines are worth their characters. Call it once, after the last window. */
    fun finish(): String {
        val titles = rows.mapNotNull { r -> r.name?.takeIf { r.control && !it.shared }?.source }
        for (r in rows) r.shown = if (plain(r.node)) {
            r.label.any { it.isLetterOrDigit() || Character.getType(it).toByte() in signs || it.isSurrogate() } &&
                r.node !in titles && generateSequence(r.node.parent) { it.parent }.take(3).none { own(it) == r.label && !it.password }
        } else r.label.isNotEmpty() || r.toggle != null || r.node.scrollable || !frame(r.node)
        return quoted(pane, 80).takeIf { p -> p.isNotEmpty() && rows.none { it.label.substringBefore(" · ").trim() == pane.trim() } }.orEmpty()
    }

    /** The name of the page: its own, else a heading near the top, else that of its [window]. */
    fun name(window: String) = pane.ifBlank {
        rows.firstOrNull { it.node.heading && plain(it.node) && it.node.area.y * 4 < h && it.label.isNotBlank() }?.label ?: window
    }.replace('\n', ' ').trim().take(80)

    /**
     * What the developer calls the large parts of the page, from the outside in, or empty. Two pages with the same names look alike to
     * this, and then it proves nothing.
     */
    val view get() = large.filter { id -> large.count { it == id } == 1 }.joinToString("/").take(400)

    private fun layout(id: String) = id.substringAfterLast('/').takeIf { "/" in id && !id.startsWith("android:") && it !in frames && "obfuscated" !in it }

    /**
     * The tab each row is, for rows side by side of which exactly one is selected. Not inside anything that scrolls: chips, stories and
     * lists hold the user's own things, and they cannot be told from tabs there.
     */
    fun tabs(): Map<Listed, WayScreen.Tab> {
        val fit = rows.filter { r ->
            val n = r.node
            (n.clickable || n.selected) && r.toggle == null && !n.editable && !n.scrollable && n.percent == null && !n.password &&
                generateSequence(n.parent) { it.parent }.none { it.scrollable }
        }
        val nodes = fit.mapTo(HashSet()) { it.node }
        val outer = fit.filter { r -> generateSequence(r.node.parent) { it.parent }.none { it in nodes } }
        val under = HashMap<UiNode, Int>()
        for (r in outer) near(r.node).forEach { under[it] = (under[it] ?: 0) + 1 }
        val bars = outer.groupBy { r -> near(r.node).firstOrNull { (under[it] ?: 0) > 1 } }
        val out = HashMap<Listed, WayScreen.Tab>()
        for ((parent, bar) in bars) {
            if (parent == null || bar.size !in 2..7 || bar.count { chosen(it.node) } != 1) continue
            val first = bar[0].node.area
            // Side by side: a column of rows with a selected one is a list.
            if (bar.any { it.node.area.y !in first.top until first.bottom } || bar.map { it.node.area }.let { all -> all.any { a -> all.any { b -> a !== b && a.has(b.x, b.y) } } }) continue
            val names = bar.map { Titles.tab(it.label.ifEmpty { it.name?.title.orEmpty() }) }
            val number = names.sorted().hashCode()
            for ((i, r) in bar.withIndex()) out[r] = WayScreen.Tab(number, names[i], chosen(r.node))
        }
        return out
    }

    private fun near(n: UiNode) = generateSequence(n.parent) { it.parent }.take(4)

    private fun chosen(n: UiNode) = n.selected || n.children.any { !it.clickable && it.visible && it.selected }

    /** A clickable box without words around something large that has them. */
    private fun frame(n: UiNode): Boolean {
        fun named(c: UiNode, depth: Int): Boolean = c.visible && depth < 8 &&
            (actionable(c) && c.area.size * 2 >= n.area.size && label(c).isNotEmpty() || c.children.any { named(it, depth + 1) })
        return n.clickable && n.children.any { named(it, 0) }
    }

    fun gaps() = PictureRule.gaps(rows.map { r ->
        val b = r.node.area
        PictureRule.Part(r.label.ifEmpty { r.name?.title ?: r.hint }, r.node.clickable && !r.node.editable && !r.node.scrollable, b.left, b.top, b.right, b.bottom)
    }, drawn)

    fun line(id: Int, r: Listed): String {
        val n = r.node
        val b = n.area
        val kind = when {
            n.password -> "password-field"
            n.editable -> "field"
            n.percent != null -> "slider"
            r.toggle != null -> "switch"
            n.clickable -> "button"
            n.scrollable -> if (n.sideways) "sideways-list" else "list"
            n.heading && plain(n) -> "heading"
            else -> "text"
        }
        val value = value(n)
        val words = when {
            value.isNotEmpty() -> described(n)
            r.label.isNotEmpty() -> r.label
            r.control || n.editable -> r.name?.title.orEmpty()
            else -> ""
        }
        return buildString {
            append("#$id $kind \"${words.replace('\n', ' ').take(140)}\"")
            if (value.isNotEmpty()) append(" has \"${quoted(value, 140)}\"")
            // The name of the row does not say what a button in it does.
            if (words.isEmpty() && !r.control && !n.editable) r.name?.let { append(" of \"${quoted(it.title, 60)}\"") }
            if (r.hint.isNotEmpty()) append(" id:${r.hint}")
            r.toggle?.let { append(if (it.partly) " partly on" else if (it.checked) " on" else " off") }
            if (n.selected) append(" selected")
            if (n.focused && n.editable) append(" focused")
            if (!n.enabled) append(" disabled")
            if (!n.password) {
                n.percent?.let { append(" $it%") }
                state(r)?.let { append(" is \"$it\"") }
                if (n.error.isNotEmpty()) append(" error \"${quoted(n.error, 80)}\"")
                if (n.enabled) {
                    val can = NativeActions.describe(n.actions)
                    if (can.isEmpty()) n.expanded?.let { append(if (it) " expanded" else " collapsed") }
                    append(can)
                }
            }
            if (kind == "list" || kind == "sideways-list") append(place(n))
            append(" (${b.x * 1000 / w} ${b.y * 1000 / h})")
        }
    }

    /** What the app itself says about the state, without what the line already tells. */
    private fun state(r: Listed): String? {
        val said = r.node.state.ifEmpty { r.toggle?.takeIf { it != r.node }?.state.orEmpty() }
        if (said.isEmpty() || r.label.contains(said)) return null
        r.node.percent?.let { p ->
            if (said.map { Character.digit(it, 10) }.filter { it >= 0 }.joinToString("") == "$p") return null
        }
        return quoted(said.split(',', '،').map { it.trim() }.filter { Rules.norm(it) !in states }.joinToString(", "), 60).ifEmpty { null }
    }

    /** "3-12 of 20" when the list counts its items, else the sides where it still goes on. A sideways list also names its first items. */
    private fun place(n: UiNode) = buildString {
        if (n.sideways) n.children.take(6).map { full(it).substringBefore(" · ").replace('\n', ' ').take(24) }.filter { it.isNotEmpty() }.take(3)
            .joinToString(", ").let { if (it.isNotEmpty()) append(" with: $it ...") }
        val seen = n.children.filter { it.visible }.mapNotNull { it.position }.toList()
        if (seen.isNotEmpty() && seen.max() < n.total && seen.max() - seen.min() + 1 < n.total) {
            append(" ${seen.min() + 1}-${seen.max() + 1} of ${n.total}")
            return@buildString
        }
        val listed = n.actions.map { it.id }
        val more = (if (n.sideways) listOf("left" to "left", "right" to "right") else listOf("up" to "above", "down" to "below"))
            .filter { NativeActions.scroll(it.first, listed) != null }.joinToString(" and ") { it.second }
        if (more.isNotEmpty()) append(" more $more")
    }

    /**
     * One element as a name on the screen can mean it. [usable]: it can be pressed or typed into. [control]: a switch or slider.
     * [field]: the name of a text field, which is not what is typed in it. [listed]: it is part of something that scrolls.
     */
    class Called(val label: String, val name: String, val shared: Boolean, val usable: Boolean, val control: Boolean = false,
        val field: String = "", val listed: Boolean = false,
        /** The titles this row may have, see [RowHeadings]. Two when nobody can tell. */
        val titles: List<String> = listOf(Titles.of(label)))

    /** How each row of a list reads, by what the rest of the same list shows. */
    fun readings(): Map<Listed, RowReading> = rows.filter { it.label.isNotEmpty() && (it.listed || it.item != null) }.groupBy { it.item?.list }.values.flatMap { all ->
        val headings = RowHeadings()
        // What is inside a row says nothing about how rows begin.
        for (row in all.filter { it.item == null } + all.filter { it.item != null }.distinctBy { it.item!!.nth }) headings.add(row.label, !row.node.clickable)
        all.map { it to headings.read(it.label) }
    }.toMap()

    companion object {
        const val MAX = 130

        /** Money, math and other signs that carry meaning on their own, such as an emoji or a star. */
        private val signs = setOf(Character.CURRENCY_SYMBOL, Character.OTHER_SYMBOL)

        /** These hold every page of an app. */
        private val frames = setOf("content", "action_bar_root", "decor_content_parent", "root", "main", "container", "fragment_container", "nav_host_fragment")

        /** What "on", "off" and "selected" already say, as Android and common apps write it. */
        private val states = setOf("on", "off", "checked", "not checked", "unchecked", "selected", "not selected", "enabled", "disabled",
            "تشغيل", "ايقاف", "قيد التشغيل", "قيد الايقاف", "مفعل", "مفعله", "غير مفعل", "غير مفعله", "مفعّل", "غير مفعّل", "مغلق", "متوقف", "معطل",
            "محدد", "غير محدد", "تم التحديد", "لم يتم التحديد", "تم وضع علامة", "لم يتم وضع علامة").mapTo(HashSet(), Rules::norm)

        /** App words inside a line stay on it and cannot close their quotes. */
        private fun quoted(s: String, most: Int) = s.replace('\n', ' ').replace('"', '\'').trim().take(most).trim()

        fun own(text: String, desc: String, hint: String, password: Boolean): String = when {
            password -> hint.ifEmpty { "password" }
            text.isNotEmpty() && desc.isNotEmpty() && !desc.contains(text) -> "$desc: $text"
            desc.isNotEmpty() -> desc
            text.isNotEmpty() -> text
            else -> hint
        }

        fun own(n: UiNode) = own(n.text, n.desc, n.hint, n.password)

        /** What is typed in a field. */
        fun value(n: UiNode) = if (n.editable && !n.password && !n.showsHint) n.text else ""

        fun described(n: UiNode) = n.desc.ifEmpty { n.hint }.ifEmpty { related(n)?.first.orEmpty() }.takeIf { it != n.text }.orEmpty()

        fun label(n: UiNode, own: String = own(n)): String = if (n.clickable || n.longClickable) full(n, own) else own

        fun full(n: UiNode, own: String = own(n)): String {
            if (n.count == 0) return own
            val parts = LinkedHashSet<String>()
            var length = 0
            fun add(x: UiNode, depth: Int, label: String) {
                if (label.isNotEmpty() && parts.add(label)) length += label.length
                if (depth == 8) return
                for (i in 0 until x.count) {
                    // Keep the complete part that crossed the limit, but fetch no more children.
                    if (length > 140) break
                    val c = x.child(i) ?: continue
                    if (c.visible && !c.clickable) add(c, depth + 1, own(c))
                }
            }
            add(n, 0, own)
            return parts.joinToString(" · ")
        }

        /** Something in [list] turns round and round, so more of it is on its way. */
        fun loading(list: UiNode, depth: Int = 0): Boolean = list.children.any {
            it.visible && (it.kind.endsWith("ProgressBar") && it.percent == null || depth < 3 && loading(it, depth + 1))
        }

        /** The element or the closest one around it that takes a press itself. Null when only a tap at its place can reach it. */
        fun presses(n: UiNode, long: Boolean = false): UiNode? =
            generateSequence(n) { it.parent }.take(6).firstOrNull { if (long) it.longClickable else it.clickable }

        private fun actionable(n: UiNode) = n.clickable || n.editable || n.checkable || n.longClickable
        private fun plain(n: UiNode) = !actionable(n) && !n.scrollable && n.percent == null

        /**
         * The only switch inside a clickable row that cannot be pressed itself. Pressing either is the same thing, so
         * they are one element: the row, with the state of the switch.
         */
        fun inner(row: UiNode): UiNode? {
            if (!row.clickable || row.editable) return null
            val found = ArrayList<UiNode>()
            fun visit(n: UiNode, depth: Int) {
                for (c in n.children) if (c.visible && !c.clickable && found.size < 2) {
                    if (c.checkable) found += c
                    if (depth < 8) visit(c, depth + 1)
                }
            }
            visit(row, 0)
            return found.singleOrNull()
        }

        private fun stateful(n: UiNode) = n.checkable || n.percent != null || inner(n) != null

        private fun related(x: UiNode): Pair<String, UiNode?>? =
            x.labeledBy?.takeIf { it.visible && !it.password }?.let { by -> own(by).takeIf { it.isNotEmpty() }?.let { it to by } }
                ?: x.tooltip.takeIf { it.isNotEmpty() }?.let { it to null }

        /**
         * The name of a control that has no words of its own, or null. Android's own relations come first, then the
         * smallest row around it that has exactly one title. [h] is the height of the screen.
         */
        fun borrowed(x: UiNode, h: Int): Borrowed? {
            if (x.password || x.scrollable || !actionable(x) && x.percent == null) return null
            val known = related(x)
            val row = if (x.editable) null else holder(x, h)
            if (known == null) return row
            val (title, by) = known
            return Borrowed(short(title), if (row == null) title else "$title · ${row.about}",
                row != null && row.shared && Rules.norm(row.title) == Rules.norm(short(title)), by)
        }

        private fun short(title: String) = title.substringBefore(" · ").replace('\n', ' ').trim().take(80)

        private fun holder(x: UiNode, h: Int): Borrowed? {
            var p = x.parent
            repeat(6) {
                val row = p ?: return null
                if (!row.visible || row.password || row.scrollable || row.collection || row.area.height * 3 > h) return null
                val item = row.clickable || row.position != null || row.parent?.let { it.collection || it.scrollable } == true
                if (item || x.percent != null) {
                    val inside = Row(row, x)
                    if (!inside.empty) return inside.name()
                }
                p = row.parent
            }
            return null
        }

        /** What [row] holds besides [x]. */
        private class Row(val row: UiNode, val x: UiNode) {
            private val loose = ArrayList<UiNode>()
            private val blocks = ArrayList<UiNode>()
            private var direct: UiNode? = null
            private var rivals = 0
            private var buttons = 0
            private val own = own(row)

            init { row.children.forEach { visit(it, 0) } }

            private fun visit(c: UiNode, depth: Int) {
                if (c == x || !c.visible || c.password || depth > 10) return
                if (actionable(c) || c.percent != null) {
                    val words = label(c)
                    when {
                        words.isEmpty() && c.children.any { holds(it, 0) } -> c.children.forEach { visit(it, depth + 1) }
                        words.isEmpty() -> if (stateful(c)) rivals++ else buttons++
                        !stateful(c) && !c.editable -> blocks += c
                    }
                    return
                }
                // The number beside a slider is its value.
                if (own(c).isNotEmpty() && Rules.norm(own(c)) !in states && (x.percent == null || own(c).any(Char::isLetter))) {
                    val target = c.labelFor
                    if (target == x) direct = c else if (target == null) loose += c
                }
                c.children.forEach { visit(it, depth + 1) }
            }

            /** True for a part that holds [x] or another control, so the box around it is only a frame. */
            private fun holds(c: UiNode, depth: Int): Boolean = c == x || c.visible && depth < 8 &&
                (c.clickable || c.children.any { holds(it, depth + 1) })

            val empty get() = own.isEmpty() && direct == null && loose.isEmpty() && blocks.isEmpty()

            /** Null when the row has several titles, or another control that the same name would fit as well. */
            fun name(): Borrowed? {
                val about = (listOf(own) + loose.map { own(it) } + blocks.map { label(it) }).filter { it.isNotEmpty() }.distinct().joinToString(" · ").take(600)
                fun of(n: UiNode, shared: Boolean) = Borrowed(short(label(n)), about.ifEmpty { own(n) }, shared, n)
                direct?.let { return of(it, row.clickable) }
                if (rivals > 0 || buttons > 0 && !stateful(x)) return null
                if (own.isNotEmpty()) return Borrowed(short(own), about, row.clickable, null)
                if (loose.isEmpty()) return blocks.singleOrNull()?.let { of(it, true) }
                // A wide pressable part beside other words has a title of its own.
                if (blocks.any { it.area.width * 2 >= row.area.width }) return null
                val texts = loose.filter { !it.heading }.ifEmpty { loose }.sortedBy { it.area.top }
                val first = texts.first()
                val title = texts.singleOrNull()
                    ?: texts.singleOrNull { it.viewId.substringAfterLast('/') == "title" }
                    ?: first.takeIf {
                        row.clickable || x.percent != null && first.area.bottom <= x.area.y ||
                            // A title with its summary below it, beside the control. A caption further up belongs to something else.
                            first.area.bottom > x.area.top && texts.zipWithNext().all { (a, b) -> b.area.y >= a.area.bottom }
                    } ?: return null
                // "D" above "Diana" may be a heading, and a control with the wrong name is worse than one without.
                if (RowHeadings.mark(label(title)) && texts.any { it != title && RowHeadings.begins(label(title), label(it), anyWord = true) }) return null
                return of(title, row.clickable)
            }
        }

        private val generic = setOf("button", "btn", "icon", "image", "img", "view", "container", "layout", "frame", "item", "root", "content",
            "widget", "holder", "wrapper", "resource", "name", "obfuscated", "action", "text", "group", "parent", "click", "clickable", "area", "the")
        private val wordParts = Regex("[A-Z]?[a-z]+|[A-Z]+")

        /** The developer's own name for a control, when it holds a real word. It is only a hint, never a label. */
        fun hint(viewId: String): String = viewId.substringAfterLast('/').takeIf { id ->
            id.length <= 40 && id.all { it.isLetterOrDigit() && it.code < 128 || it in "_-." } &&
                wordParts.findAll(id).any { it.value.length >= 3 && it.value.lowercase() !in generic }
        }.orEmpty()

        /** The same as separate words, for the check of sensitive names. */
        fun hintWords(hint: String) = wordParts.findAll(hint).joinToString(" ") { it.value.lowercase() }

        /**
         * The one element a name on the screen means: -1 for none, null for several. Only its title counts, never the rest of its
         * row. Things that can be pressed come before plain text. A switch in a row that can be pressed itself does not answer to
         * the row's name, also when the switch says that name too.
         *
         * A state or count after the name is no other name. Once [late], when nothing better appeared, punctuation and emoji may
         * differ too, but not in a list: "سارة ❤" may be another person than "سارة". Anything sensitive needs its exact name.
         */
        fun meant(wanted: String, all: List<Called>, late: Boolean = false): Int? {
            val key = Titles.key(wanted)
            if (key.isEmpty()) return -1
            val names = names(all)
            val usable = all.indices.filter { all[it].usable }
            fun found(among: List<Int>, fits: (String) -> Boolean) = among.filter { names[it].any(fits) || doubtful(all[it]).any(fits) }
            val near = usable.filter { all[it].run { Rules.ask(listOf(label, name), "") == Rules.Ask.NOTHING } }
            val match = found(usable) { it == key }
                .ifEmpty { found(near) { Titles.bare(it) == key } }
                .ifEmpty { found(all.indices.toList()) { it == key } }
                .ifEmpty { if (late && Titles.letters(key).isNotEmpty()) found(near.filter { !all[it].listed }) { Titles.letters(it) == Titles.letters(key) } else emptyList() }
            // A row that two names could mean is never pressed by one of them.
            return if (match.size > 1) null else match.firstOrNull { i -> names[i].any { it == key || Titles.bare(it) == key || late && Titles.letters(it) == Titles.letters(key) } } ?: -1
        }

        private fun doubtful(e: Called) = if (e.titles.size > 1) e.titles.map(Titles::key) else emptyList()

        /** Titles that hold the wanted words or are part of them, the likeliest first. For a question, never for a press. */
        fun similar(wanted: String, all: List<Called>): List<Int> {
            val key = Titles.letters(Titles.key(wanted))
            if (key.isEmpty()) return emptyList()
            val names = names(all)
            fun rank(name: String): Int? {
                val title = Titles.letters(name)
                return when {
                    title.isEmpty() -> null
                    title == key -> 0
                    title.startsWith(key) -> 1
                    key in title -> 2
                    title.length >= 3 && " $title " in " $key " -> 3
                    else -> null
                }
            }
            return all.indices.filter { all[it].usable || all[it].control }.mapNotNull { i ->
                doubtful(all[i]).ifEmpty { names[i].take(1) }.mapNotNull(::rank).minOrNull()?.let { i to it }
            }.sortedBy { it.second }.take(Titles.MOST).map { it.first }
        }

        /** Every name an element answers to, its title first. */
        private fun names(all: List<Called>): List<List<String>> {
            val rows = all.filter { it.usable && !it.control }.flatMapTo(HashSet()) { e -> e.titles.map(Titles::key) }
            return all.map { e ->
                when {
                    e.field.isNotEmpty() -> listOf(e.field)
                    e.control && Titles.key(e.label) in rows -> emptyList()
                    // The whole line counts too, as the model reads it.
                    e.label.isNotEmpty() -> listOf(e.titles.singleOrNull().orEmpty(), e.label, e.label.take(140))
                    e.shared || !e.usable && !e.control -> emptyList()
                    else -> listOf(e.name)
                }.map(Titles::key).filter { it.isNotEmpty() }.distinct()
            }
        }
    }
}
