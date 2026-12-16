package app.jusvoq.android

/** Window metadata only. No app text is read until the whole display passes this check. */
internal data class WindowScope(
    val id: Int,
    val owner: String?,
    val kind: Kind,
    val active: Boolean = false,
    val focused: Boolean = false,
    val fullScreen: Boolean = false,
    val edgeBar: Boolean = false,
) {
    enum class Kind { Application, System, AccessibilityOverlay, Other }

    companion object {
        fun selected(
            target: String,
            assistant: String,
            locked: Boolean,
            windows: List<WindowScope>,
        ): Int? {
            if (locked || target.isBlank() || target == assistant) return null
            var selected: Int? = null
            for (window in windows) {
                if (window.owner.isNullOrBlank() || window.id < 0) return null
                when (window.kind) {
                    Kind.Application -> {
                        if (selected != null || window.owner != target || !window.active ||
                            !window.focused || !window.fullScreen) return null
                        selected = window.id
                    }
                    Kind.System -> if (window.owner != "com.android.systemui" || !window.edgeBar ||
                        window.active || window.focused) return null
                    Kind.AccessibilityOverlay -> if (window.owner != assistant || window.focused) return null
                    Kind.Other -> return null
                }
            }
            return selected
        }
    }
}
