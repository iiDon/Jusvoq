package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * Stop on the first refused or malformed step. Only model calls consume a post-action screen, and with
 * [lookAfterSuccess] off only a failure does, because the next call of the same reply follows at once.
 */
internal suspend fun actionBatch(
    lines: List<String>,
    screen: (suspend (afterNavigation: Boolean) -> String)?,
    lookAfterSuccess: Boolean = true,
    execute: suspend (Command) -> String,
): JSONObject {
    val done = JSONArray()
    val out = JSONObject().put("ok", true).put("done", done)
    var last: Command? = null
    for (line in lines) {
        try {
            val command = Lines.parse(line)
            done.put(execute(command))
            last = command
        } catch (e: ActionFailed) {
            out.put("ok", false).put("error", "$line: ${e.message}")
            break
        } catch (e: BadLine) {
            out.put("ok", false).put("error", "$line: ${e.message}")
            break
        }
    }
    if (screen != null && (lookAfterSuccess || !out.getBoolean("ok"))) {
        val afterNavigation = done.length() == lines.size && when (last?.verb) {
            "click", "settings", "open", "search", "route", "do", "switch" -> true
            "press" -> last.text == "back"
            else -> false
        }
        out.put("screen", screen(afterNavigation))
    }
    return out
}
