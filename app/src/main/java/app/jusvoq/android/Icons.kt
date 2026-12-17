package app.jusvoq.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.createBitmap
import kotlin.math.abs

/** Finds the picture inside an element, so a drawing can mark just the icon and not the whole row. */
object Icons {
    /** The icon as its own node, when the app exposes it. */
    fun node(n: AccessibilityNodeInfo, density: Float): AccessibilityNodeInfo? {
        val row = Rect().also(n::getBoundsInScreen)
        var best: AccessibilityNodeInfo? = null
        var bestSize = 0
        fun look(x: AccessibilityNodeInfo, depth: Int) {
            if (depth > 8) return
            for (i in 0 until x.childCount) {
                val c = x.getChild(i) ?: continue
                if (!c.isVisibleToUser) continue
                val b = Rect().also(c::getBoundsInScreen)
                val picture = c.className?.endsWith("ImageView") == true || c.className?.endsWith("Image") == true
                val fits = minOf(b.width(), b.height()) >= 14 * density && maxOf(b.width(), b.height()) <= 96 * density &&
                    b.width() < row.width() * 0.8f && abs(b.width() - b.height()) < 0.5f * maxOf(b.width(), b.height())
                // Rows often end in a small arrow: the bigger picture is the icon.
                if (picture && fits && b.width() * b.height() > bestSize) { best = c; bestSize = b.width() * b.height() }
                look(c, depth + 1)
            }
        }
        look(n, 0)
        return best
    }

    /** Every icon on the screen, enlarged on one page with its element number, so a model compares clear shapes. */
    fun sheet(shot: Bitmap, elements: List<Element>, density: Float): Bitmap? {
        val icons = elements.filter { !it.node.isScrollable }.mapNotNull { e ->
            val b = node(e.node, density)?.let { Rect().also(it::getBoundsInScreen) }
                ?: e.box.takeIf { maxOf(it.width(), it.height()) <= 110 * density }
                ?: inPicture(shot, e.box, density)
            b?.takeIf { it.intersect(0, 0, shot.width, shot.height) && !it.isEmpty }?.let { e.id to it }
        }.take(48)
        if (icons.isEmpty()) return null
        val cols = 4
        val cell = 180
        val tall = 220
        val page = createBitmap(cols * cell, (icons.size + cols - 1) / cols * tall)
        val c = Canvas(page).apply { drawColor(Color.WHITE) }
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        icons.forEachIndexed { k, (id, b) ->
            val x = k % cols * cell
            val y = k / cols * tall
            val s = 150f / maxOf(b.width(), b.height())
            val w = b.width() * s / 2
            val h = b.height() * s / 2
            c.drawBitmap(shot, b, RectF(x + 90 - w, y + 85 - h, x + 90 + w, y + 85 + h), smooth)
            c.drawText("#$id", x + 90f, y + 202f, words)
        }
        return page
    }

    /** The icon from the picture of the screen: the first compact shape at either end of a row. */
    fun inPicture(shot: Bitmap, row: Rect, density: Float): Rect? {
        val r = Rect(row)
        if (!r.intersect(0, 0, shot.width, shot.height) || r.width() < r.height() * 1.6f) return null
        val px = IntArray(r.width() * r.height())
        shot.getPixels(px, 0, r.width(), r.left, r.top, r.width(), r.height())
        val found = blob(px, r.width(), r.height(), density) ?: return null
        return found.let { Rect(it[0] + r.left, it[1] + r.top, it[2] + r.left, it[3] + r.top) }
    }

    /** left, top, right, bottom of the icon inside a row's pixels, or null when nothing looks like one. */
    fun blob(px: IntArray, w: Int, h: Int, density: Float): IntArray? {
        // The most common colour is the row's background.
        val counts = HashMap<Int, Int>()
        for (i in px.indices step 7) counts.merge(px[i] and 0xF8F8F8, 1, Int::plus)
        val bg = counts.maxByOrNull { it.value }?.key ?: return null
        fun ink(x: Int, y: Int): Boolean {
            val c = px[y * w + x]
            return abs((c shr 16 and 255) - (bg shr 16 and 255)) + abs((c shr 8 and 255) - (bg shr 8 and 255)) + abs((c and 255) - (bg and 255)) > 42
        }
        val y0 = (h * 0.06f).toInt()
        val y1 = h - y0
        val used = BooleanArray(w) { x -> (y0 until y1).any { ink(x, it) } }
        val gap = (5 * density).toInt() // smaller gaps are inside the icon itself

        fun first(xs: IntProgression): IntArray? {
            val edge = (4 * density).toInt() // skip the card's own rounded border
            var from = -1
            var to = -1
            var empty = 0
            for ((i, x) in xs.withIndex()) {
                if (i < edge) continue
                if (used[x]) { if (from < 0) from = x; to = x; empty = 0 } else if (from >= 0 && ++empty > gap) break
            }
            if (from < 0) return null
            val l = minOf(from, to)
            val r = maxOf(from, to) + 1
            val rows = (y0 until y1).filter { y -> (l until r).any { ink(it, y) } }
            val t = rows.first()
            val b = rows.last() + 1
            val wide = r - l
            val tall = b - t
            val ok = wide >= 12 * density && tall >= 12 * density && wide <= 72 * density && maxOf(wide, tall) < 1.6f * minOf(wide, tall)
            return if (ok) intArrayOf(l, t, r, b) else null
        }
        return first(0 until w) ?: first(w - 1 downTo 0)
    }
}
