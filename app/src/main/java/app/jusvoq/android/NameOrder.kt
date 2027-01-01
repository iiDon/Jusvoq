package app.jusvoq.android

import java.util.TreeMap

/**
 * Where a name would stand in a list that is sorted. The order is believed only while the rows seen so far prove it, and two names are
 * compared only by letters every sorting agrees on. Phones and apps differ about ة and ى, accents, digits, signs, spaces and a leading
 * "ال" or "The", so there the answer is "unknown". Then the search simply goes on.
 */
internal class NameOrder(target: String) {
    /** [before], [after]: the closest rows that surely stand before and after the name. [size]: rows of the sorted part that ends the list. [from]: where it begins. */
    class Place(val before: Int?, val after: Int?, val from: Int, val size: Int, private val rising: Int,
        /** Every row between [before] and [after] has a title without doubt. */
        val clear: Boolean = true) {
        /** Rows in random order would pass this once in 13! times. */
        val proven get() = rising >= RISING
    }

    private enum class Script { ARABIC, LATIN }
    /** [whole] and [bare] differ only for a name with an article. */
    private class Key(val script: Script, val whole: List<Int>, val bare: List<Int>)

    private val wanted = key(target)
    private val rows = TreeMap<Int, Key?>()
    private val titles = TreeMap<Int, String>()
    private val unsure = HashSet<Int>()
    private var broken = false

    fun restart() { rows.clear(); titles.clear(); unsure.clear() }

    /**
     * The rows of one screen. Without positions they are put after the last ones, or before the first ones with [above]. Where the list
     * gives positions, a row without one is no item but the letter above a group.
     */
    fun add(all: List<NameRow>, above: Boolean = false) {
        val page = all.filter { it.position != null }.ifEmpty { all }
        if (broken || page.isEmpty()) return
        if (page[0].position != null) {
            // Two columns share a position, and nobody knows in which direction they are sorted.
            if (page.distinctBy { it.position }.size != page.size) { broken = true; return }
            for (row in page) put(row.position!!, row)
            return
        }
        val old = titles.values.toList()
        val new = page.map { it.label }
        val most = minOf(old.size, new.size)
        if (above) {
            val same = (most downTo 0).first { old.take(it) == new.takeLast(it) }
            val top = titles.firstKeyOrNull() ?: 0
            page.dropLast(same).asReversed().forEachIndexed { i, row -> put(top - 1 - i, row) }
        } else {
            val same = (most downTo 0).first { old.takeLast(it) == new.take(it) }
            val end = titles.lastKeyOrNull() ?: -1
            page.drop(same).forEachIndexed { i, row -> put(end + 1 + i, row) }
        }
    }

    private fun TreeMap<Int, String>.firstKeyOrNull() = if (isEmpty()) null else firstKey()
    private fun TreeMap<Int, String>.lastKeyOrNull() = if (isEmpty()) null else lastKey()
    private fun put(at: Int, row: NameRow) {
        titles[at] = row.label
        rows[at] = if (row.sure) key(row.title) else null
        if (row.sure) unsure -= at else unsure += at
    }

    /** Null when the rows seen say nothing about this name. Favourites and other rows above the sorted part do not count. */
    fun place(): Place? {
        if (wanted == null || broken) return null
        val run = ArrayList<Pair<Int, Key>>()
        val blocks = ArrayList<Script>() // from the end of the list
        // Only names in the script of the wanted one say where it would be. Favourites above another alphabet can be in order by chance.
        var rising = 0
        for ((at, key) in rows.descendingMap()) {
            if (key == null) continue
            val later = run.lastOrNull()?.second
            if (later?.script != key.script) {
                if (key.script in blocks) break
                blocks += key.script
            } else {
                val order = compare(key, later)
                if (order == 1) break
                if (order == -1 && key.script == wanted.script) rising++
            }
            run += at to key
        }
        val mine = blocks.indexOf(wanted.script)
        if (mine < 0) return null
        var before: Int? = null
        var after: Int? = null
        for ((at, key) in run) { // the last row first
            val block = blocks.indexOf(key.script)
            when (if (block == mine) compare(key, wanted) else if (block > mine) -1 else 1) {
                -1 -> if (before == null) before = at
                1 -> after = at
            }
        }
        if (before != null && after != null && before > after) return null
        return Place(before, after, run.last().first, run.size, rising, unsure.none { (before == null || it > before) && (after == null || it < after) })
    }

    /** The order is proven and the name stands among the rows seen, or begins with the last letter seen or the one after it. */
    fun close(): Boolean {
        val place = place()?.takeIf { it.proven } ?: return false
        if (place.after != null) return true
        val last = rows.lastEntry()?.value ?: return false
        return last.script == wanted!!.script && wanted.bare[0] - last.bare[0] <= 1
    }

    companion object {
        const val RISING = 12
        private const val ARABIC = "ابتثجحخدذرزسشصضطظعغفقكلمنهوي"
        private const val SPACE = -1

        private fun key(title: String): Key? {
            val text = title.lowercase().filter { Character.getType(it).toByte() !in listOf(Character.FORMAT, Character.NON_SPACING_MARK) && it != '\u0640' }
                .replace(Regex("[أإآٱ]"), "ا").replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty() || text.any(Char::isDigit)) return null
            val script = when (text[0]) { in 'a'..'z' -> Script.LATIN; in ARABIC -> Script.ARABIC; else -> return null }
            fun letters(s: String) = s.map { c ->
                when (c) { ' ' -> SPACE; in 'a'..'z' -> c - 'a' + 1; in ARABIC -> 100 + ARABIC.indexOf(c); else -> -2 - c.code }
            }
            val article = if (text.startsWith("the ")) 4 else if (text.startsWith("ال") && text.length > 3) 2 else 0
            return letters(text).let { Key(script, it, if (article == 0) it else letters(text.drop(article))) }
        }

        /** -1, 0 or 1, and null when that depends on who sorts. */
        private fun compare(a: Key, b: Key): Int? = compare(a.whole, b.whole).let { order -> order.takeIf { it == compare(a.bare, b.bare) } }

        private fun compare(a: List<Int>, b: List<Int>): Int? {
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] == b[i]) continue
                return if (a[i] < 0 || b[i] < 0) null else a[i].compareTo(b[i])
            }
            return a.size.compareTo(b.size)
        }

        /** How [a] and [b] are sorted, for a test. */
        internal fun order(a: String, b: String): Int? = compare(key(a) ?: return null, (key(b) ?: return null).takeIf { it.script == key(a)!!.script } ?: return null)
    }
}
