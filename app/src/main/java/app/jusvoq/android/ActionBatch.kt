package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** Stop on the first refused or malformed step. Only model calls consume a post-action screen. */
internal suspend fun actionBatch(
    lines: List<String>,
    screen: (suspend (afterBack: Boolean) -> String)?,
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
    if (screen != null) {
        val afterBack = done.length() == lines.size && last?.verb == "press" && last.text == "back"
        out.put("screen", screen(afterBack))
    }
    return out
}
