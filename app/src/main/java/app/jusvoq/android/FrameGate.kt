package app.jusvoq.android

import kotlin.math.abs

/** Per-stream comparison against the last frame accepted by the socket. */
internal class FrameGate {
    data class Grid(val width: Int, val height: Int) {
        val columns = minOf(width, if (width > height) 256 else 160)
        val rows = minOf(height, if (width > height) 160 else 256)
    }

    private var previous: Grid? = null
    private var baseline = IntArray(0)

    /** Takes ownership of the sampled pixels on success. A replacement socket needs a full frame. */
    fun offer(grid: Grid, pixels: IntArray, force: Boolean = false, send: () -> Boolean): Boolean {
        require(pixels.size == grid.columns * grid.rows)
        if (!force && grid == previous && !changed(pixels, grid.columns)) return false
        if (!send()) return false
        previous = grid
        baseline = pixels
        return true
    }

    // Two neighboring samples catch a short text stroke without reacting to isolated noise.
    private fun changed(pixels: IntArray, columns: Int): Boolean {
        fun different(i: Int) = abs(luma(pixels[i]) - luma(baseline[i])) > 10
        for (i in pixels.indices) {
            if (!different(i)) continue
            if (i % columns != 0 && different(i - 1)) return true
            if (i >= columns && different(i - columns)) return true
        }
        return false
    }

    private fun luma(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
}
