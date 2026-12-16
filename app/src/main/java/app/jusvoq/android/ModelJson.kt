package app.jusvoq.android

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Reject trailing data before any command in the first object becomes executable. */
internal fun modelObject(raw: String): JSONObject = try {
    val tokens = JSONTokener(raw)
    val value = tokens.nextValue()
    if (value !is JSONObject || '\u0000' in raw || tokens.nextClean() != '\u0000') {
        throw ActionFailed("Invalid model response")
    }
    value
} catch (_: JSONException) {
    throw ActionFailed("Invalid model response")
}

internal fun transcriptText(raw: String): String = try {
    (modelObject(raw).opt("text") as? String)?.trim().orEmpty()
} catch (_: ActionFailed) {
    ""
}

internal fun verificationAnswer(raw: String): JSONObject {
    val result = modelObject(raw)
    val yes = result.opt("yes") as? Boolean ?: throw ActionFailed("Invalid verification answer")
    return JSONObject().put("ok", true).put("answer", if (yes) "yes" else "no")
        .put("why", result.opt("why") as? String ?: "")
}

internal fun visualTargetId(raw: String): Int {
    // optInt coerces strings and truncates fractions, potentially selecting a different row.
    val id = modelObject(raw).opt("id")
    if (id !is Int || id < 0) throw ActionFailed("Invalid visual target")
    return id
}
