package app.jusvoq.android

import org.junit.Assert.*
import org.junit.Test

class LaunchTargetTest {
    private val loaded = mutableListOf<String>()
    private fun resolve(name: String, entries: List<Pair<String, String>>, watch: Boolean = false) =
        resolveLaunch(name, entries, { it.first }, { loaded += it.first; it.second }) { watch }

    @Test fun exactPackageLoadsOnlyMatchingLabelsAndPreservesAliasOrder() {
        val apps = (1..200).map { "app.$it" to "Label $it" }
        assertEquals(LaunchTarget("Label 75", "app.75", false), resolve("app.75", apps))
        assertEquals(listOf("app.75"), loaded)
        loaded.clear()
        val aliases = apps + ("app.75" to "Earlier alias")
        assertEquals("Earlier alias", resolve("app.75", aliases).label)
        assertEquals(listOf("app.75", "app.75"), loaded)
    }

    @Test fun exactPackageStillChecksCompetingLabelsWhenWatching() {
        val apps = listOf("first" to "Notes", "second" to "Other", "third" to "\u200fNotes")
        assertFalse(resolve("first", apps, watch = true).watch)
        assertEquals(listOf("first", "second", "third"), loaded)
        assertTrue(resolve("first", apps.take(2), watch = true).watch)
    }

    @Test fun labelSelectionStillRejectsAmbiguityAndUnknownApps() {
        val apps = listOf("one" to "Notes", "two" to "Notepad", "one" to "Notes")
        assertEquals(LaunchTarget("Notes", "one", true), resolve("Notes", apps, watch = true))
        assertThrows(ActionFailed::class.java) { resolve("Note", apps) }
        assertThrows(ActionFailed::class.java) { resolve("ONE", apps) }
        assertThrows(ActionFailed::class.java) { resolve("one", emptyList()) }
    }
}
