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
