package app.jusvoq.android

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Keep a stable placement during scrolling until it leaves the usable screen. */
internal inline fun choosePlacement(
    candidates: IntRange,
    previous: Int,
    fits: (Int) -> Boolean,
    covered: (Int) -> Float,
): Int {
    if (previous in candidates && fits(previous)) return previous
    var best = -1
    var least = Float.POSITIVE_INFINITY
    for (candidate in candidates) {
        if (!fits(candidate)) continue
        val score = covered(candidate)
        if (score < least) {
            least = score
            best = candidate
        }
    }
    if (best >= 0) return best
    // A very small viewport may need to clamp every option.
    return if (previous in candidates) previous else candidates.minBy { covered(it) }
}

private const val FADE_MS = 500L

/** Delay until an anchor check, the first translucent frame, or expiry. */
internal fun nextMarkCheck(anchored: Boolean, keep: Boolean, animate: Boolean, remaining: Long): Long {
    val poll = if (anchored) 80L else Long.MAX_VALUE
    if (keep) return poll
    val wake = if (animate && remaining >= FADE_MS) remaining - FADE_MS + 1 else remaining
    return minOf(poll, wake.coerceAtLeast(0L))
}

/** Where a drawing is anchored. With a [node] the drawing follows that element. */
class Place(
    var box: Rect,
    val node: AccessibilityNodeInfo?,
    val name: String = "",
    private val part: Rect? = null,
    host: Rect? = null,
    private val labelOwner: AccessibilityNodeInfo? = node,
) {
    /** The row an icon sits in, measured from the icon, so its label can go to the row's free end. */
    private val row = host?.let { Rect(it).apply { offset(-box.left, -box.top) } }
    val labelled get() = RectF(row?.let { Rect(it).apply { offset(box.left, box.top) } } ?: box)

    /** Where it is now, or null when its element is gone. [part] is a piece of the element, from its top-left. */
    fun now(): Rect? {
        val n = node ?: return box
        if (!n.refresh() || !n.isVisibleToUser) return null
        // Recycled rows can keep their accessibility ID while displaying another item.
        // An icon supplies the geometry, but its row owns the original label.
        if (name.isNotEmpty()) {
            val owner = labelOwner ?: return null
            if (owner !== n && (!owner.refresh() || !owner.isVisibleToUser)) return null
            if (ScreenReader.elementLabel(owner) != name) return null
        }
        val r = Rect().also(n::getBoundsInScreen)
        return if (part == null) r else Rect(part).apply { offset(r.left, r.top) }
    }

    /** Where the element is now; [box] glides there so a drawing never jumps. */
    var goal = box
    val x get() = box.exactCenterX()
    val y get() = box.exactCenterY()
}

/** Where the pointer waits below the island, in px: past a full reply and its line of [sites], however large the text is. */
internal fun pointerHome(density: Float, textSize: Float, sites: Boolean = false): Float {
    val scale = (textSize / (CAPTION_SP * density)).coerceAtLeast(1f)
    val lines = if (sites) CAPTION_LINES + 1 else CAPTION_LINES
    return (CAPTION_FRAME_DP + (Pointer.HOME_DP - CAPTION_FRAME_DP) * scale * lines / CAPTION_LINES) * density
}

private const val CAPTION_SP = 15f
private const val CAPTION_LINES = 3
private const val CAPTION_FRAME_DP = 28f // the gap above the reply and its padding, which do not scale

/** The full-screen layer nobody can touch: drawings, captions and the dot that shows where the agent presses. */
class Board(context: Context) : View(context) {
    private class Mark(val ink: Ink, val places: List<Place>) {
        val born = SystemClock.uptimeMillis()
        var animate = ValueAnimator.areAnimatorsEnabled()
        var length = 1f // of the drawn path, in px
        var side = -1 // keep the label on this side while it fits
        var corner = -1 // where the arrow starts, likewise
    }

    private val d = resources.displayMetrics.density
    private val marks = ArrayList<Mark>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = InkHalo.WIDTH_DP * d // past each side of the ink
    private val glow = Paint(line).apply { maskFilter = BlurMaskFilter(5 * d, BlurMaskFilter.Blur.NORMAL) }
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(15f)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val plain = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(CAPTION_SP)
    }
    /** Named things on the screen that labels should not cover. */
    var obstacles: List<Rect> = emptyList()
    private val tip = FloatArray(2)
    private var current: Mark? = null // the one being painted
    private var labelIn = 1f // how far its label has appeared
    private val pointer = Pointer(d)
    private val caption = CaptionState()
    private var captionLayout: StaticLayout? = null
    private var sites = emptyList<String>()
    private var english = false
    private var sited = false // the layout has the line of sites
    /** Top of the caption: just under the call island. */
    var captionTop = 0f
        set(v) {
            if (field == v) return
            field = v
            pointer.rest(width / 2f, homeY)
            if (captionLayout != null || pointer.visible) invalidate()
        }
    /** In our own app the pointer has nothing to show and would only cover the conversation. */
    var pointerHidden = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val homeY get() = captionTop + pointerHome(d, plain.textSize, sited)
    /** Space the caption takes below [captionTop], 0 without one. */
    val captionHeight get() = captionLayout?.let { it.height + CAPTION_FRAME_DP * d } ?: 0f
    private val later = Runnable { invalidate() } // one planned redraw at most: they must not pile up
    private val clearCaption = Runnable { caption.clear(); layoutCaption() }

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    /** The font size can change during a call. */
    override fun onConfigurationChanged(c: Configuration?) {
        super.onConfigurationChanged(c)
        if (plain.textSize == sp(CAPTION_SP)) return
        plain.textSize = sp(CAPTION_SP)
        ink.textSize = sp(15f)
        pointer.rest(width / 2f, homeY)
        layoutCaption()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutCaption()
        if (oldw <= 0 || oldh <= 0) return
        // Old pixels and cropped icon offsets no longer identify the same content.
        pointer.reset()
        removeCallbacks(later)
        obstacles = emptyList()
        marks.removeAll { mark ->
            mark.corner = -1
            mark.side = -1
            mark.ink.icon || mark.places.any { place ->
                val bounds = if (place.node == null) null else place.now()
                if (bounds == null) true else {
                    place.box = bounds
                    place.goal = bounds
                    false
                }
            }
        }
        invalidate()
    }

    /**
     * Flies the pointer to a press, or lets it pulse where it is for [Pointer.NOWHERE].
     * Only a picture: the action itself never waits for it.
     */
    fun point(x: Float, y: Float) {
        if (x < 0) pointer.pulse(width / 2f, homeY) else pointer.fly(x, y, width / 2f, 26 * d)
        postInvalidateOnAnimation()
    }

    /** Moves the pointer along with a swipe. */
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
        pointer.drag(x1, y1, x2, y2, ms)
        postInvalidateOnAnimation()
    }

    /** The assistant's reply and the [sites] it cites. It stays while [talking], then long enough to finish reading. */
    fun caption(t: String, talking: Boolean, hidden: Boolean, sites: List<String> = emptyList(), english: Boolean = false) {
        val before = caption.shown
        val clearIn = caption.update(t, talking, hidden) ?: return
        removeCallbacks(clearCaption)
        if (clearIn != CaptionState.HOLD) postDelayed(clearCaption, clearIn)
        val same = caption.shown == before && this.sites == sites
        this.sites = sites
        this.english = english
        if (!same) layoutCaption()
    }

    /** At most three lines, keeping the newest words, and one more for the sites. */
    private fun layoutCaption() {
        val text = caption.shown
        val room = minOf(width - 64 * d, 440 * d).toInt()
        sited = false
        captionLayout = if (text.isEmpty() || room <= 0) null else {
            val way = if (CaptionState.rtl(text)) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR
            fun lay(t: String) = StaticLayout.Builder.obtain(t, 0, t.length, plain, room).setTextDirection(way).build()
            val reply = CaptionState.newest(text) { lay(it).lineCount <= CAPTION_LINES }
            val names = CaptionState.sites(sites, english) { lay(it).lineCount == 1 }
            sited = names != null
            lay(if (names == null) reply else "$reply\n$names")
        }
        pointer.rest(width / 2f, homeY)
        invalidate()
    }

    private fun drawCaption(c: Canvas) {
        val l = captionLayout ?: return
        val w = (0 until l.lineCount).maxOf { l.getLineWidth(it) }
        val left = (width - w) / 2
        val top = captionTop + 18 * d
        val r = RectF(left - 16 * d, top - 10 * d, left + w + 16 * d, top + l.height + 10 * d)
        fill.color = PanelColors.CAPTION
        c.drawRoundRect(r, 18 * d, 18 * d, fill)
        line.color = PanelColors.CAPTION_EDGE // its shape stays visible over a dark app
        line.strokeWidth = d
        c.drawRoundRect(r, 18 * d, 18 * d, line)
        c.withTranslation(left - (if (l.getParagraphDirection(0) < 0) l.width - w else 0f), top) { l.draw(this) }
    }

    // ---- drawings

    fun draw(i: Ink, places: List<Place>) {
        when (i.shape) {
            "clear" -> marks.clear()
            "erase" -> if (i.id.isNotEmpty()) marks.removeAll { it.ink.id == i.id } else {
                val r = Rect(gx(i.nums[0]), gy(i.nums[1]), gx(i.nums[0] + i.nums[2]), gy(i.nums[1] + i.nums[3]))
                marks.removeAll { m -> m.places.all { r.contains(it.x.toInt(), it.y.toInt()) } }
            }
            else -> {
                if (i.id.isNotEmpty()) marks.removeAll { it.ink.id == i.id }
                marks += Mark(i, places)
                while (marks.size > MAX_MARKS) marks.removeAt(0)
            }
        }
        invalidate()
        rescheduleCheck()
    }

    private fun rescheduleCheck() {
        removeCallbacks(tick)
        if (marks.isNotEmpty()) post(tick)
    }

    /** How many drawings touch this part of the screen (0..1), so the answer card can keep clear of them. */
    fun marksIn(from: Float, to: Float) = marks.count { m -> m.places.any { it.y / height.coerceAtLeast(1) in from..to } }

    /** Fades old drawings and moves anchored ones along with their element. */
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            var delay = Long.MAX_VALUE
            var changed = false
            val removed = marks.removeAll { m ->
                val remaining = if (m.ink.keep) Long.MAX_VALUE else LIFE_MS + drawTime(m) - (now - m.born)
                if (remaining <= 0) return@removeAll true
                var anchored = false
                for (p in m.places) {
                    if (p.node == null) continue
                    anchored = true
                    val r = p.now() ?: return@removeAll true
                    if (r != p.goal) { p.goal = r; changed = true }
                }
                // onDraw schedules subsequent frames once the fade starts.
                if (m.animate && remaining < FADE_MS) changed = true
                delay = minOf(delay, nextMarkCheck(anchored, m.ink.keep, m.animate, remaining))
                false
            }
            if (changed || removed) invalidate()
            if (delay != Long.MAX_VALUE) postDelayed(this, delay)
        }
    }

    private fun gx(v: Int) = v * width / 1000
    private fun gy(v: Int) = v * height / 1000

    /** Ink runs at the asked speed; outlines and arrows take about the time a hand would. */
    private fun drawTime(m: Mark): Long =
        if (!m.animate) 0L
        else if (m.ink.shape in INK) (m.length / d / m.ink.speed * 1000).toLong()
        else (m.length / d * 0.9f).toLong().coerceIn(320, 700)

    private fun ease(t: Float) = t.coerceIn(0f, 1f).let { if (it < 0.5f) 4 * it * it * it else 1 - (2 - 2 * it).let { q -> q * q * q } / 2 }

    /** Moves [p] a step towards its element; true while it is still on the way. */
    private fun glide(p: Place): Boolean {
        if (p.box == p.goal) return false
        fun step(a: Int, b: Int) = if (abs(b - a) < 3) b else a + ((b - a) * 0.4f).toInt().let { if (it == 0) (if (b > a) 1 else -1) else it }
        p.box = Rect(step(p.box.left, p.goal.left), step(p.box.top, p.goal.top), step(p.box.right, p.goal.right), step(p.box.bottom, p.goal.bottom))
        return true
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val animate = ValueAnimator.areAnimatorsEnabled()
        var moving = false
        var expiryChanged = false
        drawCaption(c) // first, so it never hides a drawing or the pointer
        for (m in marks) {
            if (!animate && m.animate) {
                m.animate = false
                // A pending expiry can still include seconds of skipped drawing time.
                if (!m.ink.keep) expiryChanged = true
            }
            val left = if (m.ink.keep || !m.animate) 1f else ((LIFE_MS + drawTime(m) - (now - m.born)) / FADE_MS.toFloat()).coerceIn(0f, 1f)
            if (left < 1f) moving = true
            val layer = if (left < 1f) c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (left * 255).toInt()) else -1
            for (p in m.places) {
                if (!m.animate) p.box = p.goal else if (glide(p)) moving = true
            }
            val age = now - m.born
            current = m
            val drawn = if (m.ink.shape in TAGS) 0L else drawTime(m)
            labelIn = if (m.animate) ease((age - drawn * 0.7f) / 220f) else 1f
            if (paint(c, m, age)) moving = true
            if (labelIn < 1f) moving = true
            current = null
            if (layer >= 0) c.restoreToCount(layer)
        }
        if (expiryChanged) rescheduleCheck()
        val next = if (pointerHidden) -1L else pointer.draw(c, now, animate)
        if (next == 0L) moving = true else if (next > 0) { removeCallbacks(later); postDelayed(later, next) }
        if (moving) postInvalidateOnAnimation()
    }

    private fun layout(t: String, p: TextPaint, w: Int) =
        StaticLayout.Builder.obtain(t, 0, t.length, p, w.coerceAtLeast(1)).build()

    /** Draws one mark; true while it is still being drawn. */
    private fun paint(c: Canvas, m: Mark, age: Long): Boolean {
        val i = m.ink
        val p = m.places[0]
        val pad = 4 * d
        // A circle only fits something about as wide as it is tall. Around a list row it would
        // swallow half the screen, so a wide or tall element gets a snug outline instead.
        val long = p.node != null && maxOf(p.box.width(), p.box.height()) > 1.6f * minOf(p.box.width(), p.box.height())
        when (val shape = if (i.shape == "circle" && long) "box" else i.shape) {
            "box", "ellipse" -> {
                val r = if (p.node == null && i.nums.size == 2) {
                    val x = p.x
                    val y = p.y
                    RectF(x, y, minOf(x + gx(i.nums[0]), width.toFloat()), minOf(y + gy(i.nums[1]), height.toFloat()))
                } else RectF(p.box).apply {
                    inset(-pad, -pad)
                    intersect(5 * d, 5 * d, width - 5 * d, height - 5 * d) // full-width rows keep visible sides
                }
                val path = Path().apply { if (shape == "box") addRoundRect(r, 12 * d, 12 * d, Path.Direction.CW) else addArc(r, -90f, 359.9f) }
                val busy = stroke(c, m, path, age)
                if (!busy && shape == "box") {
                    fill.color = i.color and 0x00FFFFFF or 0x14000000
                    c.drawRoundRect(r, 12 * d, 12 * d, fill)
                }
                if (i.text.isNotEmpty()) beside(c, i.text, if (i.icon) p.labelled else r, i.color)
                return busy
            }
            "circle" -> {
                val r = i.nums.firstOrNull()?.takeIf { p.node == null }?.let { it * (width + height) / 2000f }
                    ?: (maxOf(p.box.width(), p.box.height()) / 2f + pad).coerceIn(24 * d, width / 2f)
                val busy = stroke(c, m, Path().apply { addArc(RectF(p.x - r, p.y - r, p.x + r, p.y + r), -90f, 359.9f) }, age)
                if (i.text.isNotEmpty()) beside(c, i.text, if (i.icon) p.labelled else RectF(p.x - r, p.y - r, p.x + r, p.y + r), i.color)
                return busy
            }
            "line" -> return stroke(c, m, Path().apply { moveTo(p.x, p.y); lineTo(m.places[1].x, m.places[1].y) }, age)
            "arrow" -> return arrow(c, m, age)
            "stroke" -> return stroke(c, m, smooth(m.places.map { PointF(it.x, it.y) }), age)
            "pen", "marker" -> {
                var x = p.x
                var y = p.y
                val pts = arrayListOf(PointF(x, y))
                i.nums.chunked(2).forEach { (dx, dy) -> x += dx * width / 1000f; y += dy * height / 1000f; pts += PointF(x, y) }
                return stroke(c, m, smooth(pts), age)
            }
            "step" -> {
                // The step badge sits on the left side of its target and pops in.
                val k = if (m.animate) (age / 220f).coerceIn(0f, 1f) else 1f
                val r = 14 * d * (if (k < 0.7f) 0.6f + 0.48f * k / 0.7f else 1.08f - 0.08f * (k - 0.7f) / 0.3f)
                val x = (if (p.node != null) p.box.left - 4 * d else p.x).coerceIn(19 * d, width - 19 * d)
                val y = p.y.coerceIn(19 * d, height - 19 * d)
                fill.color = haloFor(i.color)
                c.drawCircle(x, y, r + halo, fill)
                fill.color = i.color
                c.drawCircle(x, y, r, fill)
                ink.color = onColor(i.color)
                ink.textAlign = Paint.Align.CENTER
                c.drawText("${i.nums[0]}", x, y - (ink.ascent() + ink.descent()) / 2, ink)
                ink.textAlign = Paint.Align.LEFT
                if (i.text.isNotEmpty()) {
                    if (p.node != null) beside(c, i.text, p.labelled, i.color)
                    else beside(c, i.text, RectF(x - r, y - r, x + r, y + r), i.color)
                }
                return k < 1f
            }
            "label" -> if (p.node != null) beside(c, i.text, p.labelled, i.color) else tag(c, i.text, p.x, p.y, i.color)
            "card" -> {
                val l = layout(i.text, plain, minOf(width - (56 * d).toInt(), (280 * d).toInt()))
                val w = (0 until l.lineCount).maxOf { l.getLineWidth(it) }.coerceAtLeast(40 * d)
                val left = (p.x - w / 2).coerceIn(24 * d, maxOf(24 * d, width - w - 24 * d))
                val below = if (p.node != null) p.box.bottom + 20 * d else p.y
                val top = below.coerceAtMost(height - l.height - 40 * d)
                fill.color = PanelColors.CARD
                val r = RectF(left - 14 * d, top - 12 * d, left + w + 14 * d, top + l.height + 12 * d)
                c.drawRoundRect(r, 16 * d, 16 * d, fill)
                line.color = i.color
                line.strokeWidth = 2 * d
                c.drawRoundRect(r, 16 * d, 16 * d, line)
                c.withTranslation(left - (if (l.getParagraphDirection(0) < 0) l.width - w else 0f), top) { l.draw(this) }
            }
            "text" -> {
                val l = layout(i.text, ink, width - (32 * d).toInt())
                val w = (0 until l.lineCount).maxOf { l.getLineWidth(it) }
                val x = (p.x - w / 2).coerceIn(16 * d, maxOf(16 * d, width - w - 16 * d)) - (if (l.getParagraphDirection(0) < 0) l.width - w else 0f)
                c.withTranslation(x, p.y - l.height / 2f) {
                    ink.style = Paint.Style.STROKE // a halo keeps the words readable on any background
                    ink.strokeWidth = 5 * d
                    ink.color = if (onColor(i.color) == Color.WHITE) Color.WHITE else Color.BLACK
                    l.draw(this)
                    ink.style = Paint.Style.FILL
                    ink.color = i.color
                    l.draw(this)
                }
            }
        }
        return false
    }

    private fun onColor(c: Int) = readableOn(c)

    private fun smooth(p: List<PointF>) = Path().apply {
        moveTo(p[0].x, p[0].y)
        for (k in 1 until p.size - 1) quadTo(p[k].x, p[k].y, (p[k].x + p[k + 1].x) / 2, (p[k].y + p[k + 1].y) / 2)
        lineTo(p.last().x, p.last().y)
    }

    /** Strokes the part of [path] a hand would have drawn by now. */
    private fun stroke(c: Canvas, m: Mark, path: Path, age: Long): Boolean {
        val measure = PathMeasure(path, false)
        m.length = measure.length
        val t = if (m.animate) age / drawTime(m).toFloat().coerceAtLeast(1f) else 1f
        val seen = if (t >= 1f) m.length else m.length * (if (m.ink.shape in INK) t else ease(t))
        val part = if (seen >= m.length) path else Path().also { measure.getSegment(0f, seen, it, true) }
        if (seen < m.length && m === marks.lastOrNull() && measure.getPosTan(seen, tip, null)) pointer.hold(tip[0], tip[1]) // the pen in its hand
        val marker = m.ink.shape == "marker"
        val w = (if (m.ink.width > 0) m.ink.width.toFloat() else if (marker) 18f else if (m.ink.shape in INK || m.ink.shape == "arrow") 3.5f else 3f) * d
        if (!marker) {
            // A faint glow, then a thin contrasting halo so the line shows on any screen, then the line.
            glow.color = m.ink.color and 0x00FFFFFF or (InkHalo.GLOW_ALPHA shl 24)
            glow.strokeWidth = w + 5 * d
            c.drawPath(part, glow)
            line.color = haloFor(m.ink.color)
            line.strokeWidth = w + 2 * halo
            c.drawPath(part, line)
        }
        line.color = if (marker) m.ink.color and 0x00FFFFFF or 0x66000000 else m.ink.color
        line.strokeWidth = w
        c.drawPath(part, line)
        return seen < m.length
    }

    private fun arrow(c: Canvas, m: Mark, age: Long): Boolean {
        val end = m.places.last()
        val el = RectF(end.box)
        val from = if (m.places.size == 2) PointF(m.places[0].x, m.places[0].y) else cornerNear(el)
        // Stop just short of the element's edge instead of covering it.
        var tx = end.x
        var ty = end.y
        if (end.node != null) {
            val dx = from.x - end.x
            val dy = from.y - end.y
            val t = minOf(
                if (dx == 0f) 1f else (el.width() / 2 + 6 * d) / abs(dx),
                if (dy == 0f) 1f else (el.height() / 2 + 6 * d) / abs(dy), 1f,
            )
            tx += dx * t
            ty += dy * t
        }
        val a0 = atan2(ty - from.y, tx - from.x)
        val bend = if (m.ink.straight) 0f else hypot(tx - from.x, ty - from.y) * 0.18f
        val cx = (from.x + tx) / 2 - sin(a0) * bend
        val cy = (from.y + ty) / 2 + cos(a0) * bend
        val busy = stroke(c, m, Path().apply { moveTo(from.x, from.y); quadTo(cx, cy, tx, ty) }, age)
        if (!busy) {
            val a = atan2(ty - cy, tx - cx)
            val s = 17 * d
            val head = Path().apply {
                moveTo(tx, ty)
                lineTo(tx - s * cos(a - 0.45f), ty - s * sin(a - 0.45f))
                lineTo(tx - s * cos(a + 0.45f), ty - s * sin(a + 0.45f))
                close()
            }
            line.color = haloFor(m.ink.color)
            line.strokeWidth = 2 * halo // centred on the edge, so [halo] shows outside the head
            c.drawPath(head, line)
            fill.color = m.ink.color
            c.drawPath(head, fill)
        }
        if (m.ink.text.isNotEmpty()) tag(c, m.ink.text, from.x, from.y + (if (from.y < end.y) -18 else 18) * d, m.ink.color)
        return busy
    }

    /** A point off one corner of [el] that is still on the screen: where an arrow to it can start. */
    private fun cornerNear(el: RectF): PointF {
        val reach = 80 * d
        val m = current
        // A wide row leaves no room at its sides, so start over its own width instead.
        val wide = el.width() > width - 2 * reach
        val ways = listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1, 0 to -1, 0 to 1).map { (dx, dy) ->
            val x = if (wide) el.centerX() + dx * el.width() / 4 else (if (dx < 0) el.left else if (dx > 0) el.right else el.centerX()) + dx * reach
            val y = (if (dy < 0) el.top else el.bottom) + dy * reach
            PointF(x, y)
        }
        val pick = choosePlacement(ways.indices, m?.corner ?: -1, fits = { k ->
            ways[k].x in 20 * d..width - 20 * d && ways[k].y in 50 * d..height - 50 * d
        }) { k ->
            val p = ways[k]
            covered(RectF(p.x - 45 * d, p.y - 35 * d, p.x + 45 * d, p.y + 18 * d), el)
        }.also { m?.corner = it }
        return ways[pick]
    }

    /** How much of the app and of other drawings a rectangle would hide, leaving out what holds [target]. */
    private fun covered(r: RectF, target: RectF): Float {
        fun area(b: RectF) = maxOf(0f, minOf(r.right, b.right) - maxOf(r.left, b.left)) * maxOf(0f, minOf(r.bottom, b.bottom) - maxOf(r.top, b.top))
        var sum = 0f
        for (o in obstacles) if (!o.contains(target.centerX().toInt(), target.centerY().toInt())) sum += area(RectF(o))
        for (m in marks) if (m !== current) for (p in m.places) if (p.node != null) sum += area(RectF(p.box)) * 2
        return sum
    }

    /** Puts a label on the side of [r] where it hides the least. */
    private fun beside(c: Canvas, t: String, r: RectF, color: Int) {
        val l = layout(t, ink, width - (60 * d).toInt())
        val w = (0 until l.lineCount).maxOf { l.getLineWidth(it) } + 22 * d
        val h = l.height + 12 * d
        if (r.width() > width * 0.6f) {
            // A full-width row: sit on its border, where lists have a gap, at the end away from its text.
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            return tag(c, t, if (rtl) r.left + w / 2 + 12 * d else r.right - w / 2 - 12 * d, r.top, color)
        }
        val gap = 8 * d
        val midX = r.centerX().coerceIn(minOf(w / 2 + gap, width / 2f), maxOf(width - w / 2 - gap, width / 2f))
        val spots = listOf(
            PointF(midX, r.top - gap - h / 2), PointF(midX, r.bottom + gap + h / 2),
            PointF(r.right + gap + w / 2, r.centerY()), PointF(r.left - gap - w / 2, r.centerY()),
        )
        val m = current
        val pick = choosePlacement(spots.indices, m?.side ?: -1, fits = { k ->
            val p = spots[k]
            p.x - w / 2 >= 0 && p.x + w / 2 <= width && p.y - h / 2 >= 40 * d && p.y + h / 2 <= height - 30 * d
        }) { k ->
            val p = spots[k]
            covered(RectF(p.x - w / 2, p.y - h / 2, p.x + w / 2, p.y + h / 2), r)
        }.also { m?.side = it }
        tag(c, t, spots[pick].x, spots[pick].y, color)
    }

    /** A small filled tag centred on x,y and kept inside the screen. */
    private fun tag(c: Canvas, t: String, x: Float, y: Float, color: Int) {
        val l = layout(t, ink, width - (60 * d).toInt())
        val w = (0 until l.lineCount).maxOf { l.getLineWidth(it) }
        val left = (x - w / 2).coerceIn(18 * d, maxOf(18 * d, width - w - 18 * d))
        val top = (y - l.height / 2f).coerceIn(44 * d, maxOf(44 * d, height - l.height - 30 * d))
        if (labelIn <= 0f) return
        val r = RectF(left - 12 * d, top - 5 * d, left + w + 12 * d, top + l.height + 5 * d)
        val round = minOf(r.height() / 2, 16 * d)
        // Fades in and grows a little, instead of popping up.
        val layer = c.saveLayerAlpha(r.left - 20 * d, r.top - 20 * d, r.right + 20 * d, r.bottom + 20 * d, (labelIn * 255).toInt())
        val s = 0.9f + 0.1f * labelIn
        c.scale(s, s, r.centerX(), r.centerY())
        fill.setShadowLayer(5 * d, 0f, 2 * d, 0x55000000)
        fill.color = haloFor(color)
        c.drawRoundRect(RectF(r).apply { inset(-halo, -halo) }, round + halo, round + halo, fill)
        fill.clearShadowLayer()
        fill.color = color
        c.drawRoundRect(r, round, round, fill)
        line.color = 0xD9FFFFFF.toInt()
        line.strokeWidth = d
        c.drawRoundRect(r, round, round, line)
        ink.color = onColor(color)
        c.withTranslation(left - (if (l.getParagraphDirection(0) < 0) l.width - w else 0f), top) { l.draw(this) }
        c.restoreToCount(layer)
    }

    private companion object {
        const val LIFE_MS = 10_000L
        const val MAX_MARKS = 30
        val TAGS = setOf("step", "label", "card", "text")
        val INK = setOf("pen", "marker", "stroke")
    }
}
