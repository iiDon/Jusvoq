package app.jusvoq.android

/** The phone's side of [NameSearch]. Every function may throw [ActionFailed]. */
internal interface NamePages {
    /** A sideways list can show the same names twice in a row and still go on. */
    val sideways get() = false
    /** What the things on the screen are called now. */
    suspend fun names(): List<String>
    /** Straight to something the page already holds. False when nothing moved. */
    suspend fun jump() = false
    /** Another way to recognise it on the page that was just read, or -1. Asked only while no name is similar. */
    suspend fun other(page: Int) = -1
    /** One page further. False at the end. */
    suspend fun next(): Boolean
    /** One page the other way. */
    suspend fun back(): Boolean
}

/**
 * Looks for one name page by page. The exact title comes first on every page, and only when all of them were seen a similar one is
 * offered: "العائلة" can be further down than "العائلة الكبيرة". It never presses anything.
 */
internal object NameSearch {
    /** How many pages a search may go down. */
    const val DOWN = 6

    sealed interface Found
    data class Exact(val index: Int) : Found
    /** Recognised by [NamePages.other]. */
    data class Other(val index: Int) : Found
    /** Several things on this page have exactly this title. */
    data object Several : Found
    /** No exact one anywhere. [index]: the only similar one, back on the screen, or -1. */
    data class Similar(val titles: List<String>, val index: Int) : Found
    data object None : Found

    /** [exact]: nothing similar counts. [atOnce]: the words describe a look, so a similar name is as good as it gets. */
    suspend fun run(target: String, most: Int, exact: Boolean, atOnce: Boolean, pages: NamePages): Found {
        val near = LinkedHashMap<String, Int>()
        var before: List<String>? = null
        var names: List<String>
        var page = 0
        while (true) {
            names = pages.names()
            val i = exactly(target, names, exact) ?: return Several
            if (i >= 0) return Exact(i)
            if (!exact) for (name in names) rank(target, name)?.let { near.putIfAbsent(name, it) }
            if (atOnce && near.isNotEmpty()) break
            val on = if (page == 0 && most > 0 && pages.jump()) true else {
                if (near.isEmpty()) pages.other(page).let { if (it >= 0) return Other(it) }
                page < most && (pages.sideways || names != before) && pages.next()
            }
            if (!on) break
            before = names
            page++
        }
        val best = near.filterValues { it == near.values.max() }.keys
        val first = best.firstOrNull() ?: return None
        while (first !in names && page-- > 0 && pages.back()) names = pages.names()
        val titles = best.map(Titles::of).distinct()
        return Similar(titles, if (titles.size > 1) -1 else names.indices.singleOrNull { names[it] in best } ?: -1)
    }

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
