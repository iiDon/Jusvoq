package app.jusvoq.android

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RadialGradient
import androidx.core.graphics.PathParser
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * The pointer that shows where the agent goes. It is only a picture: it flies in
 * a small arc with a ribbon of light and ripples where it lands, and the real press never waits for it.
 * There is one pointer for the whole call: it waits where it stopped and goes on from there.
 */
class Pointer(private val d: Float) {
    private var home = false // resting where it first appeared
    private var x = -1f
    private var y = -1f
    private var sx = 0f
    private var sy = 0f
    private var cx = 0f
    private var cy = 0f
    private var ex = 0f
    private var ey = 0f
    private var fx = 0f // where a swipe found it
    private var fy = 0f
    private var start = 0L
    private var time = 0L
    private var arc = true
    private val tap = TapRipple()
    private val wave = TapRipple() // an action without a place, such as Back
    private var last = 0L // last time it had something to do
    private var drawing = false
    private var shown = 0L // when it last became visible
    private var away = true // faded out, but still remembers its place
    val visible get() = x >= 0 && !away

    // A short arrowhead with soft corners, tip at 0,0, in dp.
    private val shape = PathParser.createPathFromPathData("M27 42 Q20 20 42 27 L176 73 C200 81 189 116 164 109 L107 92 Q86 86 92 107 L109 164 C116 189 81 200 73 176 Z").apply {
        offset(-25f, -25f)
        transform(Matrix().apply { setScale(.125f, .125f) })
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(16f, 15f, 10f, intArrayOf(PointerColors.DOT_CENTER, BLUE, PointerColors.DOT_EDGE), null, Shader.TileMode.CLAMP)
    }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 14f, 18f, PointerColors.BODY_TOP, PointerColors.BODY_BOTTOM, Shader.TileMode.CLAMP)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.9f; strokeJoin = Paint.Join.ROUND; color = PointerColors.RIM
    }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3f; color = 0x59000000
        maskFilter = BlurMaskFilter(5f, BlurMaskFilter.Blur.NORMAL)
    }
    private val aura = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeWidth = 8f; alpha = 190
        shader = LinearGradient(-2f, -2f, 18f, 20f, intArrayOf(BLUE, VIOLET, PINK), null, Shader.TileMode.CLAMP)
        maskFilter = BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL)
    }
    private val ribbon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val halo = SweepGradient(0f, 0f, intArrayOf(RING_BLUE, VIOLET, RING_SKY, RING_BLUE), null)
    private val turn = Matrix()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; shader = halo }
    // The ring's colours are all mid-tone blues, so one dark halo suits every stop (ContrastTest).
    private val under = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Never fly from or ripple around a point in the previous display geometry. */
    internal fun reset() {
        home = false
        x = -1f
        y = -1f
        time = 0L
        tap.clear()
        wave.clear()
        away = true
        drawing = false
    }

    /**
     * Something happened that has no place on the screen, such as Back or opening an app: a soft ring around the
     * pointer where it already is. It never moves to an icon and never does the small push of a tap.
     */
    fun pulse(homeX: Float, homeY: Float) {
        if (x < 0) { x = homeX; y = homeY; home = true }
        val now = SystemClock.uptimeMillis()
        drawing = false
        wave.startFlight()
        wave.land(now)
        wake(now)
    }

    /** The island opened or closed: a pointer that never had a target moves along, so it keeps clear of the reply. */
    fun rest(homeX: Float, homeY: Float) { if (home) { x = homeX; y = homeY } }

    /** The first flight in this viewport comes out of the island at [fromX], [fromY]. */
    fun fly(tx: Float, ty: Float, fromX: Float, fromY: Float) {
        val now = SystemClock.uptimeMillis()
        if (x < 0) { x = fromX; y = fromY }
        begin(tx, ty, now)
        val far = hypot(tx - x, ty - y)
        time = flightMs(far / d)
        // Arc over the straight way, always bending up the screen.
        val lift = minOf(far * 0.16f, 70 * d)
        cx = (sx + ex) / 2 + (if (far > 1) abs(ey - sy) / far * lift else 0f)
        cy = (sy + ey) / 2 - (if (far > 1) abs(ex - sx) / far * lift else 0f)
        arc = true
        tap.startFlight()
    }

    /** Slides with a swipe, pressed down all the way. */
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
        if (x < 0) { x = x1; y = y1 }
        begin(x2, y2, SystemClock.uptimeMillis())
        fx = x
        fy = y
        sx = x1
        sy = y1
        time = ms
        cx = (x1 + x2) / 2
        cy = (y1 + y2) / 2
        arc = false
        tap.clear()
    }

    /** Follows the tip of a line that is being drawn. */
    fun hold(tx: Float, ty: Float) {
        home = false
        if (x < 0) { x = tx; y = ty }
        x += (tx - x) * 0.6f
        y += (ty - y) * 0.6f
        time = 0
        tap.clear()
        drawing = true
        wake(SystemClock.uptimeMillis())
    }

    private fun wake(now: Long) {
        if (away) { away = false; shown = now }
        last = now
    }

    private fun begin(tx: Float, ty: Float, now: Long) {
        home = false
        sx = x
        sy = y
        ex = tx
        ey = ty
        start = now
        wake(now)
        drawing = false
    }

    /** Leaves fast and settles softly. */
    private fun ease(u: Float) = if (u < 0.35f) 0.5f * (u / 0.35f).pow(2) else 1 - 0.5f * ((1 - u) / 0.65f).pow(3)
    private fun px(u: Float) = bend(ease(u), sx, cx, ex)
    private fun py(u: Float) = bend(ease(u), sy, cy, ey)
    private fun bend(e: Float, a: Float, b: Float, c: Float) = (1 - e) * (1 - e) * a + 2 * (1 - e) * e * b + e * e * c

    /** How long until it needs another frame: 0 at once, -1 never. */
    fun draw(c: Canvas, now: Long, animate: Boolean): Long {
        if (x < 0 || away) return -1
        var tilt = 0f
        var grow = 1f
        // Manual Canvas animation must respect the system setting too. Finish any
        // current flight without changing the actual tap or gesture timing.
        if (!animate && time > 0) {
            x = ex
            y = ey
            time = 0
            last = now
        }
        if (time > 0) {
            // The ribbon takes a moment to catch up after landing, so the flight runs a little past its end.
            val u = (now - start) / time.toFloat()
            x = px(u.coerceAtMost(1f))
            y = py(u.coerceAtMost(1f))
            if (!arc && u < JOIN) { // glides into the swipe instead of jumping to its start
                val k = (u / JOIN).let { it * it * (3 - 2 * it) }
                x = fx + (x - fx) * k
                y = fy + (y - fy) * k
            }
            if (arc && u < 1) {
                val w = sin(Math.PI * u).toFloat()
                tilt = (Math.toDegrees(atan2((ex - sx).toDouble(), (sy - ey).toDouble())).toFloat() * 0.25f).coerceIn(-28f, 28f) * w
                grow = 1 + 0.1f * w
            } else if (!arc) grow = 0.88f
            if (arc || u > JOIN + TAIL) trail(c, u)
            last = now
            if (u >= 1f) tap.land(now)
            if (u >= 1f + TAIL) time = 0
        }
        val r = tap.progress(now, animate)
        if (r in 0f..1f) {
            ripple(c, r)
            if (r < 0.35f) grow *= 1 - 0.16f * sin(Math.PI * r / 0.35f).toFloat() // a small push
        }
        val w = wave.progress(now, animate)
        if (w in 0f..1f) circle(c, (16 + 26 * (1 - (1 - w).pow(3))) * d, 2.4f * d, 210 * (1 - w), BODY * d)
        val idle = now - last
        val rest = if (drawing) DRAW_REST else REST
        val show = pointerOpacity(now - shown, rest - idle, animate)
        if (show <= 0f) { away = true; return -1 }
        val layer = if (show < 1) c.saveLayerAlpha(x - 60 * d, y - 60 * d, x + 60 * d, y + 60 * d, (show * 255).toInt()) else c.save()
        c.translate(x, y)
        c.rotate(tilt)
        // Keep the tip anchored and leave more room for ink while drawing.
        val scale = d * grow * if (drawing) 1.15f else 1.38f
        c.scale(scale, scale)
        c.drawPath(shape, aura)
        c.withTranslation(0.5f, 2.5f) { drawPath(shape, shade) }
        c.drawPath(shape, rim)
        c.drawPath(shape, body)
        c.drawCircle(18f, 18f, 5.25f, rim)
        c.drawCircle(18f, 18f, 5.25f, dot)
        c.restoreToCount(layer)
        return if (time > 0 || r in 0f..1f || w in 0f..1f || show < 1f || idle >= rest) 0 else rest - idle
    }

    /** A ribbon of light behind it, thin and clear at its far end. */
    private fun trail(c: Canvas, u: Float) {
        val n = 18
        for (i in 0 until n) {
            val a = u - TAIL * (n - i) / n
            val b = u - TAIL * (n - i - 1) / n
            if (b <= 0 || a >= 1) continue
            val k = (i + 1f) / n
            ribbon.color = blend(PINK, if (k < 0.5f) VIOLET else BLUE, if (k < 0.5f) k * 2 else 1f)
            ribbon.alpha = (235 * k * k).toInt()
            ribbon.strokeWidth = (1 + 8 * k) * d
            c.drawLine(px(a.coerceIn(0f, 1f)) + 5 * d, py(a.coerceIn(0f, 1f)) + 7 * d, px(b.coerceIn(0f, 1f)) + 5 * d, py(b.coerceIn(0f, 1f)) + 7 * d, ribbon)
        }
    }

    private fun ripple(c: Canvas, r: Float) {
        val out = 1 - (1 - r).pow(3)
        turn.setRotate(r * 90)
        turn.postTranslate(x, y)
        halo.setLocalMatrix(turn)
        ring.shader = halo
        circle(c, (4 + 24 * out) * d, (4 - 3 * out) * d, 240 * (1 - r))
        val late = ((r - 0.15f) / 0.85f).coerceIn(0f, 1f)
        circle(c, (4 + 36 * (1 - (1 - late).pow(3))) * d, 1.2f * d, 120 * (1 - late))
    }

    /** One ring of the ripple over its thin halo, both fading together. [alpha] is 0..255. */
    private fun circle(c: Canvas, radius: Float, width: Float, alpha: Float, off: Float = 0f) {
        under.color = InkHalo.DARK
        under.alpha = (Color.alpha(InkHalo.DARK) * alpha / 255).toInt()
        under.strokeWidth = width + 2 * InkHalo.WIDTH_DP * d
        c.drawCircle(x + off, y + off, radius, under)
        ring.alpha = alpha.toInt()
        ring.strokeWidth = width
        c.drawCircle(x + off, y + off, radius, ring)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((a shr s and 255) + ((b shr s and 255) - (a shr s and 255)) * t).toInt()
        return Color.rgb(ch(16), ch(8), ch(0))
    }

    internal companion object {
        /** Given as both coordinates for an action that has no place on the screen. */
        const val NOWHERE = -1
        /** Where it first appears without a target, below the island: past a caption of three lines at normal text size. See [pointerHome]. */
        const val HOME_DP = 135f
        private const val REST = 20_000L
        private const val DRAW_REST = 120L
        private const val JOIN = 0.35f
        private const val BODY = 12f // from the tip to the middle of the arrowhead, in dp
        private const val TAIL = 0.45f // ribbon length, as a share of the flight
        private const val BLUE = PointerColors.BLUE
        private const val VIOLET = PointerColors.VIOLET
        private const val PINK = PointerColors.PINK
        private const val RING_BLUE = PointerColors.RING_BLUE
        private const val RING_SKY = PointerColors.RING_SKY
    }
}

/** A tap owns one ripple. A new gesture must never move that ripple to another target. */
internal class TapRipple {
    private var pending = false
    private var landed = -1L

    fun clear() {
        pending = false
        landed = -1L
    }

    fun startFlight() {
        landed = -1L
        pending = true
    }

    fun land(now: Long) {
        if (!pending) return
        pending = false
        landed = now
    }

    fun progress(now: Long, animate: Boolean): Float {
        if (!animate) clear()
        return if (landed < 0L) -1f else (now - landed) / 520f
    }
}

/**
 * How long the flight to a target takes. The press does not wait for it and a fast phone changes the screen about
 * 100-200 ms after the press, so a slower pointer would land on the next screen.
 */
internal fun flightMs(dp: Float): Long = (90 + dp * 0.16f).toLong().coerceAtMost(210)

/** Static pointers stay fully visible until expiry, with no extra animation frames. */
internal fun pointerOpacity(visibleMs: Long, remainingMs: Long, animate: Boolean): Float = when {
    !animate -> if (remainingMs > 0L) 1f else 0f
    remainingMs < 0L -> (1f + remainingMs / 300f).coerceAtLeast(0f)
    else -> (visibleMs / 60f).coerceIn(0.3f, 1f)
}
