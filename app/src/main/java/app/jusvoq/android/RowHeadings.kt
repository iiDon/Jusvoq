package app.jusvoq.android

/**
 * How one row of a list reads. [title]: its name. [other]: its name if the first part is only the heading of a group, when nobody can
 * tell. [text]: the row without its heading, once that is sure.
 */
internal class RowReading(val title: String, val other: String?, val text: String) {
    val titles get() = listOfNotNull(title, other)
}

/**
 * Some apps put the letter of a group into its first row: "D · Diana Dixon", "D" being no name. But somebody can also be saved as "D",
 * so the other rows decide: a heading is one part more than they have, and it repeats with other letters. One such row alone can be
 * both. Then it is found by either name, and no name presses it.
 */
internal class RowHeadings {
    private val rows = LinkedHashMap<String, Boolean>()
    private var judged = false
    private var usual: Int? = null // parts of the rows without such a letter
    /** Two groups with different letters were seen, so that is how this list is built. */
    var proven = false
        get() { judge(); return field }
        private set

    /** [plain]: it cannot be pressed, so a part that repeats it can be a heading too. */
    fun add(label: String, plain: Boolean = false) {
        if (label.isNotEmpty() && rows.put(label, plain) != plain) judged = false
    }

    private fun judge() {
        if (judged) return
        judged = true
        val parts = rows.filterValues { !it }.keys.map(::parts)
        usual = parts.filter { it.size == 1 || !mark(it[0]) }.takeIf { it.size >= 2 }?.groupingBy { it.size }?.eachCount()?.maxByOrNull { it.value }?.key
        proven = parts.filter { it.size - 1 == usual && mark(it[0]) && begins(it[0], it[1], anyWord = true) }.distinctBy { fold(it[0]) }.size >= 2
    }

    fun read(label: String): RowReading {
        judge()
        val parts = parts(label)
        val first = RowReading(parts[0], null, label)
        if (parts.size < 2) return first
        val both = RowReading(parts[0], parts[1], label)
        val longer = parts.size - 1 == usual
        return when {
            // "Favourites · Mum" below a line that only says "Favourites"
            !mark(parts[0]) -> if (longer && rows[parts[0]] == true) both else first
            proven -> if (begins(parts[0], parts[1], anyWord = true)) RowReading(parts[1], null, label.substringAfter(SEPARATOR).trim()) else both
            !parts[0].any(Char::isLetter) -> if (longer || usual == null) both else first
            begins(parts[0], parts[1], anyWord = longer) -> both
            else -> first
        }
    }

    companion object {
        private const val SEPARATOR = " · "
        private val signs = setOf("#", "&", "★", "☆", "⭐", "…")

        private fun parts(label: String) = label.split(SEPARATOR).map { it.trim() }.let { all -> if (all.size > 1 && all[1].isEmpty()) listOf(all[0]) else all }
        private fun fold(text: String) = Rules.norm(text).replace('آ', 'ا').replace('ٱ', 'ا').replace("\uFE0F", "")

        /** One letter or one of the signs lists group by. */
        fun mark(part: String) = heading(part).let { it in signs || it.length == 1 && it[0].isLetter() }

        /** Google Contacts reads its group "…" aloud as "Ellipsis: …". */
        private fun heading(part: String) = fold(part).let { all -> all.substringAfterLast(": ").takeIf { it in signs } ?: all }

        /** [name] stands under the heading [mark]. [anyWord]: a list can be sorted by the last name. Nobody can check a sign. */
        fun begins(mark: String, name: String, anyWord: Boolean): Boolean {
            val letter = heading(mark)
            if (!letter.any(Char::isLetter)) return true
            val words = fold(name).split(' ').filter { it.isNotEmpty() }
            return (if (anyWord) words else words.take(1)).any { it.startsWith(letter) || it.startsWith("ال$letter") }
        }
    }
}
