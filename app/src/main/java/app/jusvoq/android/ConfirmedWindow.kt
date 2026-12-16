package app.jusvoq.android

/** A replacement dialog can belong to the same package as the original screen. */
internal fun sameConfirmedWindow(original: Int?, current: Int?) =
    original != null && original >= 0 && original == current
