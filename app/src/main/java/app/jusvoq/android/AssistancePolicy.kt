package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** Describe only available capabilities, and check them again for every command, including delegated ones. */
internal data class AssistancePolicy(val guide: Boolean, val drawing: Boolean, val silent: Boolean, val remember: Boolean) {
    fun refusal(command: Command, vision: Boolean = true): String? = when {
        guide && command.acts -> "Guide mode: the user performs all actions. Describe the next step on this screen."
        !drawing && command.verb == "draw" -> "Drawing disabled. Explain using the exact visible label and location."
        !vision && (command.target is Target.At || command.to is Target.At ||
            command.ink?.places?.any { it is Target.At } == true ||
            command.verb == "press" && command.text == "screenshot") ->
            "Screenshots disabled. Use current element numbers or exact labels only."
        silent && (command.verb == "say" || command.ink?.shape in setOf("answer", "card", "text", "label")) ->
            "Silent mode: no textual replies."
        else -> null
    }

    fun declarations(all: JSONArray, text: Boolean, vision: Boolean = true): JSONArray {
        val result = JSONArray()
        for (i in 0 until all.length()) {
            val original = all.getJSONObject(i)
            val name = original.getString("name")
            if (text && name in setOf("check", "say", "task")) continue
            if (guide && name in setOf("act", "settings", "task", "find_contact")) continue
            if (!drawing && name == "draw" || silent && name == "say") continue
            if (!remember && name in setOf("remember", "forget")) continue
            // The schema is nested. Never strip options from a catalog reused by another profile.
            val closes = text && name in setOf("act", "settings")
            val pictures = text && vision && name == "screen"
            val tool = if (name == "find" || closes || pictures) JSONObject(original.toString()) else original
            if (closes) tool.optJSONObject("parameters")?.optJSONObject("properties")?.put("finishes", JSONObject().put("type", "boolean")
                .put("description", "True only if this is the whole request or its last step and every command in it is open, search, route, settings, torch, volume, a switch or a press that starts playback, " +
                    "with nothing left to do, check or say. The app verifies each and ends the turn, or returns the result. " +
                    "To play something, search in that app, then click the best match at once, never an ad or a Short that does not match."))
            if (pictures) tool.put("parameters", JSONObject().put("type", "object").put("properties", JSONObject().put("picture",
                JSONObject().put("type", "boolean").put("description", "Also send a picture of the screen."))))
            if (name == "find") {
                tool.put("description", if (guide) "Locate a visible item on this screen without scrolling."
                    else "Search by name or appearance. Optionally scope to a sideways list by number.")
                val props = tool.getJSONObject("parameters").getJSONObject("properties")
                if (!drawing) props.remove("mark")
                if (!drawing || silent) props.remove("label")
                if (guide) props.remove("list")
                if (!vision) {
                    tool.put("description", if (guide) "Locate a visible label without scrolling."
                        else "Search readable labels, including by scrolling.")
                    props.optJSONObject("target")?.put("description", "Exact visible label")
                }
            }
            result.put(tool)
        }
        return result
    }

    fun markFeedback() = if (guide) {
        "Step marked. Wait for the user. Do not repeat the mark."
    } else {
        "Mark visible. Do not redraw it. Finish guidance only if this is the requested target. Never activate that target."
    }

    fun guidance(planner: Boolean = false) = buildString {
        appendLine("Guidance: 'where', 'how', 'show me', 'وين', 'كيف' and 'دلني' request help, not a settings change or submission.")
        appendLine("Resolve 'About me' from the active app and conversation. A personal profile differs from About phone. An unclear app needs clarification.")
        if (guide) {
            appendLine("Guide mode: stay on this page. Identify the next visible step and wait for the user. Never operate the phone.")
        } else {
            appendLine("For clear guidance requests navigate read-only to the relevant page. For a profile look under account, avatar or settings. For Android version use settings about. Stop before activating the target.")
        }
        if (drawing) {
            if (guide) {
                append("For guidance, proactively mark the next visible step once and wait. ")
            } else {
                append("For guidance, proactively mark only the requested target once. Navigate through parent menus without marking them. ")
            }
            if (!planner) append("If visible, draw directly. Otherwise find with mark=circle or box. ")
            appendLine("Use circle #N for an icon or box #N for a row. Ignore the Jusvoq overlay.")
        } else {
            appendLine("Drawing disabled. Never annotate or claim to have marked anything.")
            if (!silent) appendLine("Give directions using verified labels.")
        }
        if (silent) appendLine("Silent mode: no spoken or written replies, labels or captions. If intent is ambiguous, stop without acting.")
        if (remember && !planner) appendLine("Use remember/forget only for explicit requests about durable preferences.")
    }
}
