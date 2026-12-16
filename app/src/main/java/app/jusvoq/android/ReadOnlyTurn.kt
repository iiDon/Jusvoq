package app.jusvoq.android

/** A private reply belongs to the original session and uninterrupted window. */
internal class ReadOnlyTurn(
    private val session: SessionAccess,
    private val current: () -> SessionAccess?,
    private val unlockedWindow: () -> Any?,
) {
    private val restricted = session.restrictedPackage != null
    private val window = if (restricted) unlockedWindow() else null
    private var invalidated = false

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
}
