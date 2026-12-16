package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** Stop on the first refused or malformed step. Only model calls consume a post-action screen. */
internal suspend fun actionBatch(
    lines: List<String>,
    screen: (suspend () -> String)?,
    execute: suspend (Command) -> String,
): JSONObject {
    val done = JSONArray()
    val out = JSONObject().put("ok", true).put("done", done)
    for (line in lines) {
        try {
            done.put(execute(Lines.parse(line)))
        } catch (e: ActionFailed) {
            out.put("ok", false).put("error", "$line: ${e.message}")
            break
        } catch (e: BadLine) {
            out.put("ok", false).put("error", "$line: ${e.message}")
            break
        }
    }
    if (screen != null) out.put("screen", screen())
    return out
}
