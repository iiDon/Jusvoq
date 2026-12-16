package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/** Bind a reply to the tools offered for this chat turn or Live connection. */
internal class ToolScope(declarations: JSONArray) {
    private val names = (0 until declarations.length()).mapTo(mutableSetOf()) {
        declarations.getJSONObject(it).getString("name")
    }

    fun accepts(calls: List<JSONObject>) = accepts(calls) { it.optString("name") }
    fun acceptsLive(calls: List<ToolCall>) = accepts(calls) { it.name }

    private inline fun <T> accepts(calls: List<T>, nameOf: (T) -> String): Boolean = calls.all {
        val name = nameOf(it)
        name in names && (name != "end_call" || calls.size == 1)
    }
}
