package app.jusvoq.android

internal data class LaunchTarget(val label: String, val app: String, val watch: Boolean)

/** Resolve against one fresh launcher query. Label loads can cross process boundaries. */
internal fun <T> resolveLaunch(
    name: String,
    entries: List<T>,
    packageOf: (T) -> String,
    labelOf: (T) -> String,
    needsPromptCheck: (String) -> Boolean,
): LaunchTarget {
    val exact = entries.filter { packageOf(it) == name }
    if (exact.isNotEmpty()) {
        // Multiple launcher aliases can belong to one package. Keep the sorted-first choice.
        val label = exact.minOf(labelOf)
        val watch = needsPromptCheck(name) && run {
            val expected = label.withoutBidiMarks()
            entries.none { packageOf(it) != name && labelOf(it).withoutBidiMarks() == expected }
        }
        return LaunchTarget(label, name, watch)
    }

    val apps = entries.map { labelOf(it) to packageOf(it) }.distinct().sortedBy { it.first }
    val i = Rules.pick(name, apps.map { it.first })
        ?: throw ActionFailed("several apps match '$name': use the exact name")
    if (i < 0) throw ActionFailed("no installed app called '$name'")
    val (label, target) = apps[i]
    val watch = needsPromptCheck(target) && run {
        val expected = label.withoutBidiMarks()
        apps.none { it.second != target && it.first.withoutBidiMarks() == expected }
    }
    return LaunchTarget(label, target, watch)
}
