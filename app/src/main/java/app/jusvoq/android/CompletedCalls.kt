package app.jusvoq.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * The tool calls that already ran during one user request. A gateway may resend a finished call after a retry
 * or reconnect, and a model that sees no result for it may ask again. Some gateways also reuse short IDs across
 * turns, so an ID alone proves nothing. A call counts as the same only when its ID, name and arguments all match.
 */
internal class CompletedCalls {
    private val ran = HashSet<String>()

    fun has(call: ToolCall) = kept(call) && key(call) in ran

    /** Call this once the tool has run, whatever it answered. A call without an ID cannot be matched, so it is never kept. */
    fun add(call: ToolCall) {
        if (kept(call)) ran += key(call)
    }

    // Reading the screen changes nothing, and a model must always be able to look again before it reports success.
    private fun kept(call: ToolCall) = call.id.isNotEmpty() && call.name != "screen"

    private fun key(call: ToolCall) = JSONArray().put(call.id).put(call.name).put(canonical(call.args)).toString()

    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted()
            .joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(value.opt(it)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is String -> JSONObject.quote(value)
        null, JSONObject.NULL -> "null"
        else -> value.toString()
    }

    companion object {
        /** What the model reads when it asks for a call that already ran. Nothing was dispatched. */
        fun refusal(): JSONObject = JSONObject().put("ok", false).put("already_done", true).put("error",
            "Already done: this exact call ran earlier in this request and was not run again. " +
                "Check the screen, then choose the next step.")
    }
}
