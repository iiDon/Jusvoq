package app.jusvoq.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameGateTest {
    private val grid = FrameGate.Grid(960, 1920)
    private val blank = IntArray(grid.columns * grid.rows)
    private val gate = FrameGate()

    // Compare both grids at cell centers on the same synthetic black-and-white screen.
    private fun compareSmallChange(changed: (Int, Int) -> Boolean) {
        fun sample(columns: Int, rows: Int) = IntArray(columns * rows) { i ->
            val x = (2 * (i % columns) + 1) * grid.width / (2 * columns)
            val y = (2 * (i / columns) + 1) * grid.height / (2 * rows)
            if (changed(x, y)) 0xffffff else 0
        }
        val legacy = sample(24, 48)
        assertFalse(legacy.count { it != 0 } > 6)
        assertTrue(gate.offer(grid, blank) { true })
        assertTrue(gate.offer(grid, sample(grid.columns, grid.rows)) { true })
    }

    @Test fun digitStroke() = compareSmallChange { x, y ->
        // The lower-left stroke disappears when a seven-segment 8 changes to 9.
        x in 110..117 && y in 124..143
    }

    @Test fun toggleThumbMoves() = compareSmallChange { x, y ->
        val dy = y - 540
        fun inside(center: Int) = (x - center) * (x - center) + dy * dy <= 18 * 18
        inside(180) != inside(214)
    }

    @Test fun idleAndIsolatedNoiseDoNotSendOrMoveTheBaseline() {
        assertTrue(gate.offer(grid, blank) { true })
        val noise = IntArray(blank.size) { 0x090909 }
        // Consecutive in memory but on opposite edges of the screen.
        noise[grid.columns - 1] = 0xffffff
        noise[grid.columns] = 0xffffff
        assertFalse(gate.offer(grid, blank) { error("idle") })
        assertFalse(gate.offer(grid, noise) { error("noise") })
        assertTrue(gate.offer(grid, IntArray(blank.size) { 0x101010 }) { true })
    }

    @Test fun rotationAndReplacementSocketResendEvenOnAUniformScreen() {
        val rotated = FrameGate.Grid(grid.height, grid.width)
        assertEquals(grid.rows, rotated.columns)
        assertEquals(grid.columns, rotated.rows)
        assertTrue(FrameGate.Grid(4320, 7680).let { it.columns * it.rows <= 40960 })
        assertTrue(gate.offer(grid, blank) { true })
        assertTrue(gate.offer(rotated, blank) { true })
        assertFalse(gate.offer(rotated, blank) { error("duplicate") })
        assertTrue(gate.offer(rotated, blank, force = true) { true })
    }

    @Test fun failedSendDoesNotConsumeAChange() {
        val changed = blank.copyOf().apply { this[0] = 0xffffff; this[1] = 0xffffff }
        assertTrue(gate.offer(grid, blank) { true })
        var sends = 0
        assertFalse(gate.offer(grid, changed) { ++sends > 1 })
        assertFalse(gate.offer(grid, blank) { error("lost baseline") })
        assertTrue(gate.offer(grid, changed) { ++sends > 1 })
        assertFalse(gate.offer(grid, changed) { error("duplicate") })
        assertEquals(2, sends)
    }
}
