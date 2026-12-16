package app.jusvoq.android

import org.json.JSONArray

/** Describe only available capabilities, and check them again for every command, including delegated ones. */
internal data class AssistancePolicy(val guide: Boolean, val drawing: Boolean, val silent: Boolean, val remember: Boolean) {
    fun refusal(command: Command): String? = when {
        guide && command.acts -> "Guide mode: the user performs all actions. Describe the next step on this screen."
        !drawing && command.verb == "draw" -> "Drawing disabled. Explain using the exact visible label and location."
        silent && (command.verb == "say" || command.ink?.shape in setOf("answer", "card", "text", "label")) ->
            "Silent mode: no textual replies."
        else -> null
    }

    fun declarations(all: JSONArray, text: Boolean, vision: Boolean = true): JSONArray {
        val result = JSONArray()
        for (i in 0 until all.length()) {
            val tool = all.getJSONObject(i)
            val name = tool.getString("name")
            if (text && name in setOf("check", "say", "task")) continue
            if (guide && name in setOf("act", "settings", "task", "find_contact")) continue
            if (!drawing && name == "draw" || silent && name == "say") continue
            if (!remember && name in setOf("remember", "forget")) continue
            if (name == "find") {
                tool.put("description", if (guide) "Locate a visible item on this screen without scrolling."
                    else "Search by name or appearance. Optionally scope to a sideways list by number.")
                val props = tool.getJSONObject("parameters").getJSONObject("properties")
                if (!drawing) props.remove("mark")
                if (!drawing || silent) props.remove("label")
                if (guide) props.remove("list")
                if (!vision) {
                    tool.put("description", "Locate a readable label in the accessibility tree.")
                    props.optJSONObject("target")?.put("description", "Exact visible label")
                }
            }
            result.put(tool)
        }
        return result
    }

    fun guidance(planner: Boolean = false) = buildString {
        appendLine("Guidance: 'where', 'how', 'show me', 'وين', 'كيف' and 'دلني' request help, not a settings change or submission.")
        appendLine("Resolve 'About me' from the active app and conversation. A personal profile differs from About phone. If ambiguous, pause for clarification.")
        if (guide) {
            appendLine("Guide mode: stay on this page. Identify the next visible step and wait for the user. Never operate the phone.")
        } else {
            appendLine("For clear guidance requests navigate read-only to the relevant page. For a profile look under account, avatar or settings. For Android version use settings about. Stop before activating the target.")
        }
        if (drawing) {
            append("For guidance, proactively mark the next visible target. ")
            if (!planner) append("Use find with mark=circle for a single target or draw directly. ")
            appendLine("Use circle #N for an icon or box #N for a row. Verify the returned mark. Ignore the Jusvoq overlay.")
        } else {
            appendLine("Drawing disabled. Never annotate or claim to have marked anything.")
            if (!silent) appendLine("Give directions using verified labels.")
        }
        if (silent) appendLine("Silent mode: no spoken or written replies, labels or captions. If intent is ambiguous, stop without acting.")
        if (remember && !planner) appendLine("Use remember/forget only for explicit requests about durable preferences.")
    }
}
