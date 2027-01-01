package app.jusvoq.android

import java.util.TreeMap
import kotlin.math.abs

/**
 * One item of a list. [position]: its place from 0, when the list tells Android. [label]: all that it says, and [plain] when it cannot
 * be pressed. [sure]: no doubt about the title, see [RowHeadings].
 */
internal class NameRow(val title: String, val position: Int?, val label: String = title, val plain: Boolean = false, val sure: Boolean = true)

/**
 * The list on the screen that was just read. [total]: how many items it has now, or 0. [jumps]: it can go straight to a position.
 * [loading]: it shows that more is on its way. [up]: it can move up from here.
 */
internal class NameList(val rows: List<NameRow>, val total: Int = 0, val jumps: Boolean = false, val loading: Boolean = false, val up: Boolean = false)

/** Rows that are there before their names are: "…", or one and the same text in most of them. */
internal object Placeholder {
    private val dots = Regex("[\\s.…·•_–—-]*")

    /** The titles in [rows] that stand for a name still to come. [wanted] is never one. */
    fun of(rows: List<NameRow>, wanted: String): Set<String> {
        val same = rows.groupingBy { it.title }.eachCount().filterValues { it >= 3 && it * 2 > rows.size }.keys
        return rows.map { it.title }.filterTo(HashSet()) { (it in same || dots.matches(it)) && Titles.key(it) != Titles.key(wanted) }
    }
}

/** The phone's side of [NameSearch]. Every function may throw [ActionFailed], also because the user stopped or corrected it. */
internal interface NamePages {
    /** A sideways list can show the same names twice in a row and still go on. */
    val sideways get() = false
    fun now(): Long
    /** What the things on the screen are called now. */
    suspend fun names(): List<String>
    /** The list among them, or null. Of the screen [names] just read. */
    fun list(): NameList? = null
    /** Straight to something the page already holds. False when nothing moved. */
    suspend fun jump() = false
    /** Another way to recognise it on the page that was just read, or -1. Asked only while no name is similar. */
    suspend fun other(page: Int) = -1
    /** One page further. False at the end. */
    suspend fun next(): Boolean
    /** One page the other way. */
    suspend fun back(): Boolean
    /** A short wait before the same screen is read again. */
    suspend fun again() {}
    /** Straight to this position of [list]. False when it did not get there. */
    suspend fun goTo(position: Int) = false
    /** Waits a moment for a list that is still loading. True when it goes on now. */
    suspend fun more() = false
    /** The page has its own search, and the model was not told so a moment ago: then it searches here once more on purpose. */
    suspend fun ownSearch() = OwnSearch.NONE
    enum class OwnSearch { NONE, SHOWN, /** Only on the first screen. */ ABOVE }
}

/**
 * Looks for one name page by page. The exact title comes first on every page, and only when all of them were seen a similar one is
 * offered: "العائلة" can be further down than "العائلة الكبيرة". It never presses anything.
 */
internal object NameSearch {
    /** Screens a search always looks at before it believes that a sorted list has passed the name, and the most it goes back. */
    const val DOWN = 6
    /** Any number: the time is the limit. */
    const val ALL = Int.MAX_VALUE
    /** About as long as somebody watches a list move without asking what is wrong. */
    const val BUDGET_MS = 8_000L
    /** Once a sorted list proved that the name is not there, only a similar one is left to find. */
    const val SIMILAR_MS = 3_000L
    /** Of a sorted part that a page by page search believes. A block of favourites is shorter. */
    private const val SORTED = 24

    sealed interface Found
    data class Exact(val index: Int) : Found
    /** Recognised by [NamePages.other]. */
    data class Other(val index: Int) : Found
    /** Several things on this page have exactly this title. */
    data object Several : Found
    /** No exact one anywhere. [index]: the only similar one, back on the screen, or -1. */
    data class Similar(val titles: List<String>, val index: Int) : Found
    data object None : Found

    enum class Ended {
        /** Nothing more comes. */
        END,
        /** The list is sorted and does not have the name where it would be. */
        SORTED,
        /** The list goes on, but [BUDGET_MS] are over. */
        TIME,
        /** The caller wanted no more pages. */
        PAGES,
        /** Too long to go through, and the page has a search of its own that needs one step. */
        OWN_SEARCH,
    }

    /** What the search did, for the one who asked. [names]: how many different ones it saw. [whole]: it saw the list from its start to its end.
     * [above]: screens up to the similar name that was not scrolled back to. [unread]: rows that never showed a name of their own. */
    class Trip(val ended: Ended, val names: Int, val whole: Boolean, val above: Int = 0, val unread: Int = 0, val total: Int = 0) {
        /** The name is really not there, as far as a list can tell. */
        val sure get() = ended != Ended.OWN_SEARCH && unread == 0

        /** In a few words, for the model. */
        fun told(): String = searched() + if (above > 0) ". The similar one is about $above screens up" else ""

        private fun searched() = when (ended) {
            Ended.END -> if (unread > 0) "about $names names, but about $unread rows showed no name of their own, perhaps because they were still loading" else if (whole) "the whole list, about $names names" else "from here to the end of the list, about $names names. What is above was not searched"
            Ended.SORTED -> "the list is sorted and has no such name where it would be"
            Ended.TIME -> "about $names names in ${BUDGET_MS / 1000} seconds, and the list goes on. The same search again continues from here"
            Ended.PAGES -> "about $names names"
            Ended.OWN_SEARCH -> "$names of about $total names, not searched further"
        }
    }

    /** [exact]: nothing similar counts. [atOnce]: the words describe a look, so a similar name is as good as it gets. */
    suspend fun run(target: String, most: Int, exact: Boolean, atOnce: Boolean, pages: NamePages, report: (Trip) -> Unit = {}): Found =
        Search(target, most, exact, atOnce, pages).run { run().also { report(trip()) } }

    /** [step]: screens away from the first one. */
    private class Near(val rank: Int, val step: Int, val position: Int?)

    private class Search(val target: String, val most: Int, val exact: Boolean, val atOnce: Boolean, val pages: NamePages) {
        private val near = LinkedHashMap<String, Near>()
        private val order = NameOrder(target)
        private val seen = HashSet<String>()
        private val counted = HashSet<String>()
        private val covered = HashSet<Int>()
        private var raw = emptyList<String>()
        private var names = emptyList<String>() // without the headings that are surely no names
        private var second = emptyList<String>() // the other name of a row that may begin with a heading, or empty
        private val headings = RowHeadings()
        private val kept = TreeMap<Int, NameRow>()
        private var proven = false
        private var list: NameList? = null
        private var total = 0
        private var grew = false
        private var step = 0
        private var moves = 0
        private var stale = 0 // pages in a row without a new name
        private var begin = 0L
        private var ended = Ended.END
        private var whole = false
        /** Where the list was when the search began, once it jumped away. */
        private var origin: Int? = null

        private var above = 0
        private val titles = HashMap<Int, String>()

        private var blank = emptySet<String>() // of this screen, see [Placeholder]
        private val unread = HashSet<Int>()
        private val listed = HashSet<String>()
        private var hazy = 0 // the same in a list that does not number its rows
        private var vain = 0 // waits in a row that brought no names

        fun trip() = Trip(ended, if (ended == Ended.OWN_SEARCH) rowsSeen else counted.size, whole && ended == Ended.END, above, unread.size + hazy, total)
        private fun spent() = pages.now() - begin
        private val lasting get() = !pages.sideways && spent() >= BUDGET_MS

        /** Reads the page. Not null when the search is over. */
        private suspend fun look(above: Boolean = false): Found? {
            read()
            if (blank.isNotEmpty() && vain < 2) {
                val until = pages.now() + LOADING_MS
                var tries = 0
                while (blank.isNotEmpty() && here() == -1 && pages.now() < until && tries++ < 2 * AGAIN) { pages.again(); read() }
                vain = if (blank.isEmpty()) 0 else vain + 1
            }
            val real = names.indices.filter { names[it].isNotEmpty() && Titles.of(names[it]) !in blank }
            stale = if (real.count { seen.add(raw[it]) } > 0 || blank.isNotEmpty()) 0 else stale + 1
            real.mapTo(counted) { raw[it] }
            list?.let { now ->
                if (now.total > total && total > 0) grew = true
                total = now.total
                val rows = now.rows.filter { it.title !in blank }
                order.add(rows, above)
                for (row in rows) row.position?.let { kept[it] = row }
                if (headings.proven && !proven) { // now the rows from before can be read too
                    proven = true
                    kept.replaceAll { _, row -> read(row) }
                    if (kept.isNotEmpty()) order.add(kept.values.toList())
                    for ((at, row) in kept) titles[at] = row.title
                }
                rows.mapTo(listed) { it.title }
                for (row in now.rows) row.position?.let { covered += it; if (row.title in blank) unread += it }
                for (row in rows) row.position?.let { unread -= it; titles[it] = headings.read(row.label).run { other ?: title } }
                hazy += now.rows.count { it.position == null && it.title in blank }
            }
            val i = here() ?: return Several
            if (i >= 0) return Exact(i)
            if (!exact) for (at in real) listOf(second[at], names[at]).filter { it.isNotEmpty() }.mapNotNull { name -> rank(target, name)?.let { name to it } }
                .maxByOrNull { it.second }?.let { (name, rank) -> near.putIfAbsent(name, Near(rank, step, position(name))) }
            return null
        }

        /** The thing on this page with the wanted name, like [exactly]. */
        private fun here(): Int? = exactly(target, names, exact).let { if (it == -1) exactly(target, second, exact) else it }

        private fun read(row: NameRow) = headings.read(row.label).let { NameRow(it.title, row.position, row.label, row.plain, it.other == null) }

        private suspend fun read() {
            raw = pages.names()
            val now = pages.list()
            now?.rows?.forEach { headings.add(it.label, it.plain) }
            val labels = now?.rows.orEmpty().mapTo(HashSet()) { it.label }
            val readings = raw.map { if (it in labels) headings.read(it) else null }
            names = raw.mapIndexed { i, name -> readings[i]?.text ?: name }
            second = readings.map { it?.other.orEmpty() }
            list = now?.run { NameList(rows.map(::read), total, jumps, loading, up) }
            blank = list?.let { Placeholder.of(it.rows, target) }.orEmpty()
        }

        private fun position(name: String) = list?.rows?.let { rows -> rows.find { it.title == Titles.of(name) || headings.read(it.label).other == name } ?: rows.firstOrNull() }?.position

        suspend fun run(): Found {
            look()?.let { return it }
            whole = list?.up != true
            if (atOnce && near.isNotEmpty() || most == 0) {
                if (near.isEmpty()) pages.other(0).let { if (it >= 0) return Other(it) }
                ended = Ended.PAGES
                return offer()
            }
            begin = pages.now()
            if (pages.jump()) {
                moves++
                step++
                look()?.let { return it }
            }
            // Asking a model takes its own time.
            if (near.isEmpty()) pages.other(moves).let { if (it >= 0) return Other(it) }
            if (atOnce && near.isNotEmpty()) return offer()
            begin = pages.now()
            val now = list
            if (!pages.sideways && !atOnce && now != null && now.jumps && now.rows.size >= 3 && now.rows.all { it.position != null } && now.total > now.rows.size + 1) {
                origin = now.rows.first().position
                when (val end = straight()) { null -> Unit; None -> return offer(); else -> return end }
            }
            return paged() ?: offer()
        }

        // ---- a list that goes straight to a position ----

        private var lost = 0

        private suspend fun probe(position: Int): Found? {
            moves++
            val there = pages.goTo(position)
            var end = look()
            var tries = 0
            while (end == null && there && !around(position) && tries++ < AGAIN) { pages.again(); end = look() }
            // A row without a name is not asked for again. One that was never on the screen is.
            if (there && around(position)) covered += position else lost++
            return end
        }

        /** Right after a jump Android can still hand out the rows of the old place. */
        private fun around(position: Int) = list?.rows?.mapNotNull { it.position }.orEmpty().let { it.isNotEmpty() && position in it.min()..it.max() }

        private fun open(range: IntRange) = range.firstOrNull { it !in covered }

        /** [None]: it is over and nothing exact is there. Null: the list does not do what it offers, so go on page by page. */
        private suspend fun straight(): Found? {
            var sorted: NameOrder.Place? = null
            // An unsorted list shows itself on its last page, which has to be seen anyway.
            var ask = total - 1
            for (i in 1..PROBES) {
                if (lost > 0 || lasting) break
                probe(ask)?.let { return it }
                val first = list?.rows?.firstOrNull()?.position ?: break
                val place = order.place()
                if (place == null) { if (0 in covered) break else { ask = 0; continue } }
                if (ask > 0 && place.from > first) break
                val from = (place.before ?: -1) + 1
                val to = (place.after ?: total) - 1
                val gap = open(from..to)
                if (gap == null) { sorted = place.takeIf { it.proven && it.clear && unread.none { row -> row in from..to } }; break }
                ask = maxOf(from, (from + to) / 2 - list!!.rows.size / 2).let { if (it in covered) gap else it }
            }
            if (sorted != null) {
                ended = Ended.SORTED
                if (exact) return None.also { home() }
            }
            var cursor = sorted?.let { it.after ?: total } ?: origin!!
            var again = false
            while (lost < 3) {
                if (spent() >= if (sorted != null) SIMILAR_MS else BUDGET_MS) {
                    if (sorted == null) ended = Ended.TIME else if (near.isEmpty()) home()
                    return None
                }
                // What starts with the wanted name stands right after its place, and nothing is more similar.
                val at = if (sorted != null && near.values.any { it.rank == 3 }) starting(sorted.after ?: total) ?: return None
                    else open(cursor until total) ?: open(0 until minOf(cursor, total))
                if (at == null) {
                    if (sorted == null && (list?.loading == true || grew) && pages.more()) { look()?.let { return it }; if (open(0 until total) != null) continue }
                    if (unread.isNotEmpty() && !again) { // by now their names may be there
                        again = true
                        vain = 0
                        covered -= unread
                        cursor = 0
                        continue
                    }
                    whole = unread.isEmpty()
                    if (near.isEmpty()) home()
                    return None
                }
                probe(at)?.let { return it }
                cursor = at
            }
            return null
        }

        /** The next row after [from] that nobody saw yet, unless the names that start with the wanted one end before it. */
        private fun starting(from: Int): Int? {
            for (at in from until total) {
                if (at !in covered) return at
                if (titles[at]?.let { rank(target, it) != 3 } == true) return null
            }
            return null
        }

        /** Nothing was found, so the user gets the page back as it was. */
        private suspend fun home() { origin?.let { at -> if (list?.rows?.firstOrNull()?.position != at) pages.goTo(at) } }

        // ---- page by page ----

        /** Rows of the list, without what else is on the page. */
        private val rowsSeen get() = if (covered.isEmpty()) listed.size else covered.size

        /** [pace]: ms for one more screen. */
        private fun tooLong(pace: Long): Boolean {
            val now = list ?: return false
            if (pages.sideways || atOnce || now.jumps || now.total <= 0 || now.rows.isEmpty()) return false
            val screens = (now.total - rowsSeen) / maxOf(1, now.rows.size - 1)
            return screens * pace > BUDGET_MS - spent() && !order.close()
        }

        private suspend fun paged(): Found? {
            var paging = 0
            var from = 0L
            var down = true
            var turned = false
            val low = !whole // it began somewhere below the start
            fun turn() {
                down = false
                turned = true
                seen.clear()
                order.restart()
                list?.let { order.add(it.rows) }
            }
            while (true) {
                if (moves >= most) { ended = Ended.PAGES; return null }
                if (lasting) { ended = Ended.TIME; return null }
                if (paging == 1 && tooLong(pages.now() - from)) when (pages.ownSearch()) {
                    NamePages.OwnSearch.NONE -> Unit
                    NamePages.OwnSearch.SHOWN -> { ended = Ended.OWN_SEARCH; return null }
                    // One screen back, so the model finds it at once.
                    NamePages.OwnSearch.ABOVE -> { ended = Ended.OWN_SEARCH; if (if (down) pages.back() else pages.next()) { step += if (down) -1 else 1; return look() }; return null }
                }
                val upwards = low && !pages.sideways && !turned && list?.up == true
                val place = if (moves >= DOWN) order.place()?.takeIf { it.proven && it.size >= SORTED } else null
                if (place != null) {
                    val passed = if (down) place.after != null && (place.before != null || !upwards) else place.before != null
                    if (passed && place.clear) { ended = Ended.SORTED; return null }
                    // Every name from here on comes later, so it can only be above.
                    if (!passed && down && place.after != null) turn()
                }
                val was = raw
                from = pages.now()
                var grown = false
                var on = if (down) pages.next() else pages.back()
                if (!on && down && (list?.loading == true || grew)) { on = pages.more(); grown = on }
                // The list was at its end already, perhaps from the last search.
                if (!on && down && moves == 0 && upwards) { turn(); on = pages.back() }
                if (!on) break
                moves++
                paging++
                if (!grown) step += if (down) 1 else -1
                look(above = !down)?.let { return it }
                if (near.isEmpty()) pages.other(moves).let { if (it >= 0) return Other(it) }
                if (atOnce && near.isNotEmpty()) return null
                if (!pages.sideways && !grown && blank.isEmpty() && (raw == was || stale >= 2)) break
            }
            ended = Ended.END
            whole = (whole || turned) && unread.isEmpty() && hazy == 0
            return null
        }

        // ---- what is similar ----

        private suspend fun offer(): Found {
            val top = near.values.maxOfOrNull { it.rank } ?: return None
            val best = near.filterValues { it.rank == top }
            val (first, at) = best.entries.first()
            fun gone() = first !in names && first !in second
            if (gone()) {
                val away = step - at.step
                if (at.position != null && list?.jumps == true && lost == 0) {
                    if (pages.goTo(at.position)) read()
                    var tries = 0
                    while (gone() && tries++ < AGAIN) { pages.again(); read() }
                }
                else if (abs(away) <= DOWN) {
                    var left = abs(away)
                    while (gone() && left-- > 0 && (if (away > 0) pages.back() else pages.next())) read()
                } else above = maxOf(away, 0)
            }
            val titles = best.keys.map(Titles::of).distinct()
            return Similar(titles, if (titles.size > 1) -1 else names.indices.singleOrNull { names[it] in best || second[it] in best } ?: -1)
        }
    }

    private const val PROBES = 16
    /** Reads of a screen after a jump until it shows the new place. */
    private const val AGAIN = 8
    /** How long a screen of placeholders gets to show its names. After two waits for nothing the list is taken as it is. */
    private const val LOADING_MS = 600L

    /** -1 for none, null for several. A state or count after the name is no other name. */
    private fun exactly(target: String, names: List<String>, exact: Boolean): Int? {
        val i = Rules.exactRow(target, names)
        if (exact || i == null || i >= 0) return i
        val key = Titles.key(target)
        val same = names.indices.filter { Titles.bare(Titles.key(Titles.of(names[it]))) == key }
        return if (same.size > 1) null else same.firstOrNull() ?: -1
    }

    /** The higher the likelier. A name counts more than the rest of its row, such as a message. */
    private fun rank(target: String, name: String): Int? {
        val wanted = Rules.norm(target)
        val title = Rules.norm(Titles.of(name))
        return when {
            wanted.isEmpty() -> null
            title.startsWith(wanted) -> 3
            wanted in title -> 2
            wanted in Rules.norm(name) -> 1
            else -> null
        }
    }
}

/** The search an app has on its own page. The model is told about it, nobody types into it by themselves. */
internal object PageSearch {
    /** [name]: its title or the name of the field. [id]: the developer's words for it. [listed]: inside something that scrolls. */
    class Thing(val name: String, val id: String, val field: Boolean, val pressable: Boolean, val listed: Boolean)

    // Folded spellings, see [Rules.norm].
    private val word = Regex("(?<![\\p{L}\\p{N}])(?:search|find|(?:ال)?بحث|ابحث|ابحثي)(?![\\p{L}\\p{N}])")
    private val button = Regex("^(?:search|(?:ال)?بحث|ابحث)(?![\\p{L}\\p{N}])")
    private val alone = Regex("^(?:search|(?:ال)?بحث|ابحث)[ .…]*$")

    /** Which one of [all] it is, or -1. A field comes before a button. */
    fun of(all: List<Thing>): Int {
        val field = all.indexOfFirst { it.field && (word.containsMatchIn(Rules.norm(it.name)) || word.containsMatchIn(it.id)) }
        if (field >= 0) return field
        return all.indexOfFirst { t ->
            val name = Rules.norm(t.name)
            // A chat can be called "Search party".
            t.pressable && if (t.listed) alone.matches(name) else name.length <= 40 && button.containsMatchIn(name) || name.isEmpty() && word.containsMatchIn(t.id)
        }
    }

    fun told(line: String?) = "This page has its own search" + (line?.let { ": $it" } ?: " at its top") + ". Use it with the name instead of scrolling or searching again."
}
