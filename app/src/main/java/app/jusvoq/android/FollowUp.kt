package app.jusvoq.android

/**
 * May a step chosen before the last one's result still run after it? Only when it does not depend on
 * the screen, or when everything it touches was already shown to the model and is still there.
 */
internal object FollowUp {
    /** One element of a screen, without Android types. */
    data class Spot(val id: Int, val label: String, val window: Int, val pressable: Boolean, val editable: Boolean,
        /** The name a switch has from its row, and everything that can make it sensitive. See [Element]. */
        val name: String = "", val shared: Boolean = false, val names: List<String> = listOf(label),
        val control: Boolean = false, val field: String = "")
    class Screen(val spots: List<Spot>, val texts: String)

    private class Use(val target: Target, val press: Boolean)
    class Plan internal constructor(private val uses: List<Pair<Target, Spot>>, private val pressed: Set<Target>) {
        /** Every target is still the same element, in the window in front, and still harmless to press. */
        fun valid(now: Screen?, activeWindow: Int?): Boolean = uses.isEmpty() || now != null && uses.all { (target, was) ->
            val spot = find(target, now)
            spot != null && spot.id == was.id && spot.window == activeWindow && (target !in pressed || harmless(spot, now.texts))
        }
    }

    /** [shown]: the screens the model was given, newest first. Null means the step must not wait. */
    fun plan(call: ToolCall, ahead: ToolCall, shown: List<Screen>): Plan? {
        if (call.name == "find") return if (call.args.optString("list").isBlank()) Plan(emptyList(), emptySet()) else null
        val lines = lines(call) ?: return null
        // The same step again is a retry, not a next step.
        if (lines.any { it in lines(ahead).orEmpty() }) return null
        val uses = lines.flatMap { line ->
            val command = try { Lines.parse(line) } catch (_: BadLine) { return null }
            uses(command) ?: return null
        }
        val found = uses.map { use ->
            // A number means what it meant on the screen it came from. A name means the latest screen.
            val screens = if (use.target is Target.Ref) shown else shown.take(1)
            val (spot, screen) = screens.firstNotNullOfOrNull { s -> find(use.target, s)?.let { it to s } } ?: return null
            if (use.press && !harmless(spot, screen.texts)) return null
            use.target to spot
        }
        return Plan(found, uses.filter { it.press }.mapTo(HashSet()) { it.target })
    }

    private fun lines(call: ToolCall): List<String>? = when (call.name) {
        "settings" -> listOf("settings " + call.args.optString("target").lowercase())
        "act", "draw" -> {
            val list = call.args.optJSONArray("lines")
            val all = if (list != null) (0 until list.length()).map { list.optString(it) } else call.args.optString("lines").lines()
            all.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null }
        }
        else -> null
    }

    /** What a command touches, or null when it depends on a screen, focus or position nobody can check. */
    private fun uses(c: Command): List<Use>? = when (c.verb) {
        "open", "search", "route", "settings", "alarm", "timer", "wait", "say", "note" -> emptyList()
        "click", "hold" -> named(listOf(c.target), press = true)
        "type" -> if (c.enter) null else named(listOf(c.target), press = false)
        "scroll" -> named(listOf(c.target), press = false)
        "set" -> named(listOf(c.target), press = true)
        "draw" -> named(c.ink!!.places, press = false)
        else -> null // press KEY, drag, link, do (its action has a name of its own to check)
    }

    private fun named(targets: List<Target?>, press: Boolean): List<Use>? =
        targets.map { if (it == null || it is Target.At) return null else Use(it, press) }

    private fun find(target: Target, screen: Screen): Spot? = when (target) {
        is Target.Ref -> screen.spots.find { it.id == target.id }
        // The same order of preference as the press itself.
        is Target.Named -> ScreenText.meant(target.text,
            screen.spots.map { ScreenText.Called(it.label, it.name, it.shared, it.pressable || it.editable, it.control, it.field) })?.let(screen.spots::getOrNull)
        is Target.At -> null
    }

    /** Sending, paying and unknown buttons need the result of the step before them first. */
    private fun harmless(spot: Spot, texts: String) =
        spot.names.first().isNotBlank() && Rules.ask(spot.names, texts) == Rules.Ask.NOTHING

    fun screen(s: Snapshot) = Screen(s.elements.map {
        Spot(it.id, it.label, it.node.windowId, it.node.isClickable, it.node.isEditable, if (it.control) it.name else "", it.shared, it.names, it.control, it.field)
    }, s.texts)
}
