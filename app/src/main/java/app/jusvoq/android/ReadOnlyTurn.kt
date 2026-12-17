package app.jusvoq.android

import org.json.JSONObject

/** A private reply belongs to the original session and uninterrupted window. */
internal class ReadOnlyTurn(
    private val session: SessionAccess,
    private val current: () -> SessionAccess?,
    private val unlockedWindow: () -> Any?,
) {
    private val restricted = session.restrictedPackage != null
    private val window = if (restricted) unlockedWindow() else null
    @Volatile private var invalidated = false

    fun valid(): Boolean {
        if (invalidated) return false
        if (session !== current() || restricted && (window == null || window !== unlockedWindow())) {
            invalidated = true
        }
        return !invalidated
    }

    fun requireCurrent() {
        if (!valid()) throw ActionFailed("Private screen changed")
    }

    /** A replacement connection must request its own observation with a fresh ID. */
    fun liveResult(origin: Any?, currentSocket: Any, result: JSONObject): JSONObject? = when {
        currentSocket !== origin -> null
        !valid() -> JSONObject().put("ok", false).put("screen", "Screen unavailable")
        else -> result
    }
}

/** Build the request, then confirm the window once more. Nothing is sent after a switch, a lock or a new session. */
internal inline fun <T> sendIfCurrent(guard: ReadOnlyTurn?, build: () -> String, send: (String) -> T): T {
    val payload = build()
    guard?.requireCurrent()
    return send(payload)
}
