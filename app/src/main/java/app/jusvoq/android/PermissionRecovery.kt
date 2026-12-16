package app.jusvoq.android

// Dismissing a first prompt can leave the rationale flag false. Allow a retry.
internal fun needsPermissionSettings(granted: Boolean, attempts: Int, showRationale: Boolean?): Boolean =
    !granted && attempts >= 2 && showRationale == false
