package app.jusvoq.android

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.WindowManager.LayoutParams
import androidx.core.graphics.PathParser
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sin

internal fun islandTouchHalfHeight(visualHeight: Float, density: Float, collapsed: Boolean): Float =
    if (collapsed) maxOf(visualHeight / 2, 24f * density) else visualHeight / 2

/** The island keeps its size beside the camera, so its words grow only as far as they fit. */
internal fun islandTextScale(fontScale: Float) = fontScale.coerceIn(1f, 1.3f)

/**
 * The call, living around the front camera. Small: sound waves and the call time. A tap opens it with
 * the mute and hang-up buttons, and it closes by itself.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Island(context: Context, private val wm: WindowManager, private val onOutside: (MotionEvent) -> Unit) : View(context) {
    /** A value that moves like a real spring. */
    private val english = Prefs(context).english
    private class Spring(var at: Float) {
        var goal = at
        private var speed = 0f
        val still get() = at == goal && speed == 0f

        fun step(dt: Float, animate: Boolean) {
            if (still) return
            if (!animate) { at = goal; speed = 0f; return }
            repeat(4) {
                speed += ((goal - at) * 300f - speed * 25f) * dt / 4
                at += speed * dt / 4
            }
            if (abs(goal - at) < 0.001f && abs(speed) < 0.01f) { at = goal; speed = 0f }
        }
    }

    private val d = resources.displayMetrics.density
    private val born = Spring(0f) // 0 hidden behind the camera, 1 out
    private val open = Spring(0f)
    private val bars = FloatArray(5)
    private var tint = GREY
    private var glow = 0f
    private var state = CallState()
    private var lastFrame = 0L
    private var gone: (() -> Unit)? = null
    private var camera = 0f // centre of the camera, from the top
    private var byHand = false
    private var big = false // the window has room for the open island
    private var barBottom = 0f // of the status bar and any camera cutout

    /** Where the free screen below the island starts, in px. Called each time it moves. */
    var onBottom: (Float) -> Unit = {}
    var bottom = 0f
        private set(v) { if (field != v) { field = v; onBottom(v) } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = resources.getFont(if (english) R.font.jusvoq_latin else R.font.jusvoq_arabic)
    }
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private var screenWidth = 0f
    private var textScale = islandTextScale(resources.configuration.fontScale)
    private var lastSecond = -1L
    private var elapsed = "0:00"
    private val mic = PathParser.createPathFromPathData(MIC)
    private val loudIcon = PathParser.createPathFromPathData(LOUD)
    private val hangUp = PathParser.createPathFromPathData(HANG_UP)
    private val spin = Matrix()
    private val glowBounds = RectF()
    private val lights = listOf(BLUE, GREY, RED, GREEN, ORANGE).associateWith { color ->
        SweepGradient(0f, 0f, intArrayOf(color and 0x00FFFFFF, color, color and 0x00FFFFFF), floatArrayOf(0.1f, 0.5f, 0.9f))
    }
    private val body = RectF()
    private var speakerAction = View.NO_ID
    private val close = Runnable { set(false) }
    private val later = Runnable { invalidate() } // one planned redraw at most: they must not pile up
    private val shrink = Runnable { if (open.goal == 0f) fit(false) }

    val params = LayoutParams(
        0, 0, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        if (Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
    }

    init {
        contentDescription = if (english) "Jusvoq call" else "مكالمة Jusvoq"
        setOnClickListener {
            CallService.attention()
            // While a reply is read, the first tap stops it. The next one opens the controls as usual.
            if (open.goal != 0f || !CallService.stopReply()) set(open.goal == 0f, hand = true)
        }
        ViewCompat.addAccessibilityAction(this, (if (english) "Toggle microphone" else "كتم الميكروفون أو تشغيله")) { _, _ -> mute(); true }
        ViewCompat.addAccessibilityAction(this, (if (english) "End call" else "إنهاء المكالمة")) { _, _ -> CallService.stop(context); true }
        updateSpeakerAction()
    }

    private fun updateSpeakerAction() {
        if (state.written) {
            if (speakerAction != View.NO_ID) ViewCompat.removeAccessibilityAction(this, speakerAction)
            speakerAction = View.NO_ID
        } else if (speakerAction == View.NO_ID) {
            val label = if (english) "Toggle speaker" else "تبديل مكبّر الصوت"
            speakerAction = ViewCompat.addAccessibilityAction(this, label) { _, _ ->
                if (!state.written) Call.flipSpeaker(context)
                !state.written
            }
        }
    }

    private val smallW get() = minOf(190 * d, screenWidth * 0.46f)
    private val bigW get() = minOf(screenWidth - 20 * d, 400 * d)

    private var sessionVisible = false

    fun show(inSession: Boolean) {
        measureCamera()
        setSessionVisible(inSession)
        wm.addView(this, params)
    }

    fun setSessionVisible(visible: Boolean) {
        sessionVisible = visible
        importantForAccessibility = if (visible) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
        removeCallbacks(later)
        set(false)
        open.step(0f, animate = false)
        born.goal = if (visible) 0f else 1f
        if (visible) born.step(0f, animate = false)
        fit(false)
    }

    /** Slips back behind the camera, then leaves. */
    fun hide(done: () -> Unit) {
        if (sessionVisible) {
            done()
            return
        }
        removeCallbacks(close)
        open.goal = 0f
        born.goal = 0f
        gone = done
        postInvalidateOnAnimation()
    }

    fun render(s: CallState) {
        // Out of the way as soon as it starts to work, unless the user has just opened it.
        if (s.phase == Phase.Acting && state.phase != Phase.Acting && !byHand) set(false)
        if (s.phase != state.phase || s.muted != state.muted || s.micBusy != state.micBusy || s.speaker != state.speaker || s.written != state.written) {
            stateDescription = buildString {
                append(status(s))
                if (s.muted && s.phase != Phase.Listening) append(if (english) ", muted" else "، الميكروفون مكتوم")
                if (!s.written && s.speaker) append(if (english) ", speaker on" else "، مكبّر الصوت يعمل")
            }
        }
        val modeChanged = state.written != s.written
        state = s
        if (modeChanged) updateSpeakerAction()
        postInvalidateOnAnimation()
    }

    private fun measureCamera() {
        val m = wm.maximumWindowMetrics
        screenWidth = m.bounds.width().toFloat()
        val hole = m.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty }
        // Only a camera near the middle can wear the island; otherwise it sits in the middle by itself.
        val middle = hole != null && abs(hole.centerX() - m.bounds.width() / 2) < 30 * d
        params.x = if (middle) hole!!.centerX() - m.bounds.width() / 2 else 0
        // The reported hole starts at the screen edge, so the status bar's middle is the better guide.
        val bar = m.windowInsets.getInsets(android.view.WindowInsets.Type.statusBars()).top
        camera = maxOf(bar / 2f, 24 * d)
        barBottom = maxOf(bar, m.windowInsets.displayCutout?.safeInsetTop ?: 0).toFloat()
        bottom = maxOf(barBottom, camera + SMALL_H / 2 * d)
    }

    override fun onConfigurationChanged(c: Configuration?) {
        super.onConfigurationChanged(c)
        textScale = islandTextScale(resources.configuration.fontScale)
        measureCamera()
        fit(big)
    }

    /** The window is only as large as the island, so the app around it stays touchable. */
    private fun fit(large: Boolean) {
        big = large
        // Keep WATCH_OUTSIDE_TOUCH alive for takeover with a single transparent
        // pixel in the status bar while the session owns the controls.
        if (sessionVisible) {
            params.width = 1
            params.height = 1
        } else {
            params.width = ((if (large) bigW else smallW) + 16 * d).toInt()
            val belowCenter = if (large) (BIG_H - SMALL_H / 2 + 16) * d
                else maxOf((SMALL_H / 2 + 6) * d, islandTouchHalfHeight(SMALL_H * d, d, true))
            params.height = ceil(camera + belowCenter).toInt()
        }
        if (isAttachedToWindow) wm.updateViewLayout(this, params)
    }

    private fun set(on: Boolean, hand: Boolean = false) {
        byHand = on && hand
        removeCallbacks(close)
        removeCallbacks(shrink)
        if (on) {
            if (!big) fit(true)
            val timeout = accessibility?.getRecommendedTimeoutMillis(
                if (hand) 4000 else 2300, AccessibilityManager.FLAG_CONTENT_CONTROLS
            ) ?: 4000
            postDelayed(close, timeout.toLong())
        }
        open.goal = if (on) 1f else 0f
        postInvalidateOnAnimation()
    }

    private fun mute() = CallService.mute()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (BuildConfig.DEBUG) android.util.Log.i("Jusvoq", "outside touch: tool ${e.getToolType(0)} device ${e.deviceId}")
                if (open.goal == 1f && e.getToolType(0) != MotionEvent.TOOL_TYPE_UNKNOWN) set(false)
                onOutside(e)
            }
            MotionEvent.ACTION_UP -> {
                if (sessionVisible || body.isEmpty || e.x < body.left || e.x >= body.right) return true
                val halfHeight = islandTouchHalfHeight(body.height(), d, open.goal == 0f)
                if (e.y < body.centerY() - halfHeight || e.y >= body.centerY() + halfHeight) return true
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                when {
                    open.goal == 0f -> performClick()
                    hypot(e.x - endX(), e.y - rowY()) < 28 * d -> CallService.stop(context)
                    hypot(e.x - muteX(), e.y - rowY()) < 28 * d -> { mute(); set(true, hand = true) }
                    !state.written && hypot(e.x - loudX(), e.y - rowY()) < 28 * d -> { Call.flipSpeaker(context); set(true, hand = true) }
                    else -> set(false)
                }
            }
        }
        return true
    }

    private fun rowY() = body.top + (SMALL_H + 6 + 28) * d
    private val direction get() = if (english) 1f else -1f
    private fun endX() = width / 2f + direction * (bigW / 2 - 40 * d)
    private fun muteX() = endX() - direction * 57 * d
    private fun loudX() = muteX() - direction * 57 * d

    override fun onDraw(c: Canvas) {
        if (sessionVisible) return
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrame) / 1000f).coerceIn(0f, 0.032f)
        lastFrame = now
        val animate = ValueAnimator.areAnimatorsEnabled()
        born.step(dt, animate)
        open.step(dt, animate)
        if (born.still && born.at == 0f) gone?.let { gone = null; post(it); return }
        if (open.still && open.at == 0f && born.still && big) { removeCallbacks(shrink); post(shrink) }

        val o = open.at
        val h = lerp(SMALL_H * d, BIG_H * d, o)
        val w = lerp(lerp(SMALL_H * d, smallW, born.at), bigW, o)
        val top = camera - SMALL_H / 2 * d
        body.set(width / 2f - w / 2, top, width / 2f + w / 2, top + h)
        bottom = maxOf(barBottom, body.bottom)
        val round = minOf(h / 2, lerp(SMALL_H / 2 * d, 38 * d, o.coerceIn(0f, 1f)))

        val phase = state.phase
        val quiet = (state.muted || state.micBusy) && phase == Phase.Listening
        val color = when {
            phase == Phase.Connecting -> GREY
            quiet -> RED
            phase == Phase.Speaking -> BLUE
            phase == Phase.Acting -> ORANGE
            else -> GREEN
        }
        tint = if (animate) mix(tint, color, 0.15f) else color
        glow += ((if (phase == Phase.Listening) 0f else 1f) - glow) * 0.1f

        val show = (born.at * 2 - 1).coerceIn(0f, 1f)
        fill.color = IslandColors.BACKGROUND
        fill.alpha = (born.at * 4 * 255).toInt().coerceIn(0, 255)
        c.drawRoundRect(body, round, round, fill)
        // A light that runs around the edge while it works or talks.
        if (animate && glow > 0.02f) {
            val light = lights.getValue(color)
            spin.setRotate(now % 2400 / 2400f * 360)
            spin.postTranslate(body.centerX(), body.centerY())
            light.setLocalMatrix(spin)
            edge.shader = light
            edge.strokeWidth = 2 * d
            edge.alpha = (glow * show * 255).toInt()
            glowBounds.set(body)
            glowBounds.inset(d, d)
            c.drawRoundRect(glowBounds, round - d, round - d, edge)
            edge.shader = null
        }

        val loud = animate && wave(now, phase, quiet)
        c.withClip(body) {
            val small = ((1 - o * 3).coerceIn(0f, 1f) * show)
            if (small > 0) {
                val indicatorX = if (english) body.left + 27 * d else body.right - 27 * d
                if (state.muted || state.micBusy) mutedIcon(this, indicatorX, camera, 17 * d, RED, Color.BLACK, (small * 255).toInt())
                else paintBars(this, indicatorX, camera, 18 * d, small)
                words.textSize = 14 * d * textScale
                words.textAlign = Paint.Align.CENTER
                words.color = tint
                words.alpha = (small * 255).toInt()
                val timerX = if (english) body.right - 30 * d else body.left + 30 * d
                drawText(time(), timerX, camera - (words.ascent() + words.descent()) / 2, words)
            }
            val large = ((o - 0.45f) / 0.45f).coerceIn(0f, 1f) * show
            if (large > 0) paintOpen(this, large)
        }

        removeCallbacks(later)
        if (animate && (!born.still || !open.still || loud || phase != Phase.Listening || glow > 0.02f || tint != color)) {
            postInvalidateOnAnimation()
        } else {
            // No microphone polling when muted. Wake up at the next elapsed second.
            val untilTick = 1000L - (System.currentTimeMillis() - state.startedAt).coerceAtLeast(0) % 1000
            postDelayed(later, if (animate && !state.muted) minOf(90L, untilTick) else untilTick)
        }
    }

    private fun paintOpen(c: Canvas, a: Float) {
        val y = rowY()
        val alpha = (a * 255).toInt()
        val pop = 0.8f + 0.2f * a
        // End
        fill.color = RED
        fill.alpha = alpha
        c.drawCircle(endX(), y, 25 * d * pop, fill)
        icon(c, hangUp, endX(), y, 26 * d * pop, Color.WHITE, alpha)
        // Mute: white when on, as on a phone call
        fill.color = if (state.muted) Color.WHITE else IslandColors.KEY
        fill.alpha = alpha
        c.drawCircle(muteX(), y, 25 * d * pop, fill)
        if (state.muted) mutedIcon(c, muteX(), y, 24 * d * pop, Color.BLACK, Color.WHITE, alpha)
        else icon(c, mic, muteX(), y, 24 * d * pop, Color.WHITE, alpha)
        // Loudspeaker: white when on
        if (!state.written) {
            fill.color = if (state.speaker) Color.WHITE else IslandColors.KEY
            fill.alpha = alpha
            c.drawCircle(loudX(), y, 25 * d * pop, fill)
            icon(c, loudIcon, loudX(), y, 24 * d * pop, if (state.speaker) Color.BLACK else Color.WHITE, alpha)
        }
        // Who and what, on the reading side
        val start = if (english) body.left else body.right
        val nearest = if (state.written) muteX() else loudX()
        val available = abs(start - nearest) - 33 * d
        val showWave = available >= 165 * d
        if (showWave) {
            val face = start + direction * 36 * d
            fill.color = tint
            fill.alpha = alpha * 50 / 255
            c.drawCircle(face, y, 22 * d * pop, fill)
            paintBars(c, face, y, 21 * d, a)
        }
        val inset = (if (showWave) 68 else 22) * d
        val x = start + direction * inset
        val room = (available - inset).coerceAtLeast(1f)
        words.textAlign = if (english) Paint.Align.LEFT else Paint.Align.RIGHT
        words.textSize = 17 * d * textScale
        words.color = Color.WHITE
        words.alpha = alpha
        val status = status(state)
        val wide = words.measureText(status)
        if (wide > room) words.textSize *= room / wide
        c.drawText(status, x, y - 2 * d, words)
        words.textSize = 14 * d * textScale
        words.color = tint
        words.alpha = alpha
        c.drawText(time(), x, y + (4 + 14 * textScale) * d, words)
    }

    private fun status(s: CallState) = when {
        s.phase == Phase.Connecting -> if (english) "Connecting" else "جارٍ الاتصال"
        s.phase == Phase.Speaking -> if (english) "Speaking" else "يتحدّث"
        s.phase == Phase.Acting -> if (english) "Working" else "ينفّذ طلبك"
        s.muted -> if (english) "Muted" else "مكتوم"
        s.micBusy -> if (english) "Microphone busy" else "الميكروفون مشغول"
        else -> if (english) "Listening" else "يستمع إليك"
    }

    private fun mutedIcon(c: Canvas, x: Float, y: Float, size: Float, ink: Int, background: Int, alpha: Int) {
        icon(c, mic, x, y, size, ink, alpha)
        val offset = size * 0.41f
        edge.strokeCap = Paint.Cap.ROUND
        edge.color = background
        edge.alpha = alpha
        edge.strokeWidth = size * 0.25f
        c.drawLine(x - offset, y - offset, x + offset, y + offset, edge)
        edge.color = ink
        edge.alpha = alpha
        edge.strokeWidth = size * 0.11f
        c.drawLine(x - offset, y - offset, x + offset, y + offset, edge)
    }

    private fun icon(c: Canvas, path: android.graphics.Path, x: Float, y: Float, size: Float, color: Int, alpha: Int) {
        fill.color = color
        fill.alpha = alpha
        c.withTranslation(x - size / 2, y - size / 2) {
            scale(size / 24, size / 24)
            drawPath(path, fill)
        }
    }

    /** Moves the bars with the real sound: the user's while listening, the agent's while it talks. */
    private fun wave(now: Long, phase: Phase, quiet: Boolean): Boolean {
        val sound = when {
            quiet -> 0f
            phase == Phase.Speaking -> Call.voice.value
            phase == Phase.Listening -> Call.level.value
            else -> -1f
        }
        var moving = false
        for (i in bars.indices) {
            val beat = (sin(now / 1000.0 * 2 * PI * (1.7 + i * 0.37) + i * 1.9) * 0.5 + 0.5).toFloat()
            val goal = if (sound < 0) 0.2f + 0.5f * (sin(now / 1000.0 * 5 - i * 0.8) * 0.5 + 0.5).toFloat() // a wave that travels: busy
            else (sound * 1.6f).coerceAtMost(1f) * SHAPE[i] * (0.45f + 0.55f * beat)
            bars[i] += (goal - bars[i]) * (if (goal > bars[i]) 0.45f else 0.18f)
            if (bars[i] > 0.02f) moving = true
        }
        return moving
    }

    private fun paintBars(c: Canvas, x: Float, y: Float, tall: Float, a: Float) {
        fill.color = tint
        fill.alpha = (a * 255).toInt()
        val thick = tall * 0.15f
        for (i in bars.indices) {
            val bx = x + (i - 2) * thick * 1.75f
            val half = maxOf(thick, tall * bars[i]) / 2
            c.drawRoundRect(bx - thick / 2, y - half, bx + thick / 2, y + half, thick / 2, thick / 2, fill)
        }
    }

    private fun time(): String {
        val s = if (state.startedAt == 0L) 0 else ((System.currentTimeMillis() - state.startedAt) / 1000).coerceAtLeast(0)
        if (lastSecond != s) {
            lastSecond = s
            elapsed = "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
        return elapsed
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int): Int {
            val x = a shr s and 255
            val y = b shr s and 255
            return if (abs(x - y) < 8) y else x + ((y - x) * t).toInt()
        }
        return Color.rgb(ch(16), ch(8), ch(0))
    }

    private companion object {
        const val SMALL_H = 37f
        const val BIG_H = 118f
        val SHAPE = floatArrayOf(0.55f, 0.85f, 1f, 0.8f, 0.5f)
        const val GREEN = IslandColors.GREEN
        const val BLUE = IslandColors.BLUE
        const val ORANGE = IslandColors.ORANGE
        const val RED = IslandColors.RED
        const val GREY = IslandColors.GREY
        const val MIC = "M12,14c1.66,0 2.99,-1.34 2.99,-3L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6C9,12.66 10.34,14 12,14zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72H17.3z"
        const val LOUD = "M3,9v6h4l5,5L12,4L7,9L3,9zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z"
        const val HANG_UP = "M12,9c-1.6,0 -3.15,0.25 -4.6,0.72v3.1c0,0.39 -0.23,0.74 -0.56,0.9 -0.98,0.49 -1.87,1.12 -2.66,1.85 -0.18,0.18 -0.43,0.28 -0.7,0.28 -0.28,0 -0.53,-0.11 -0.71,-0.29L0.29,13.08C0.11,12.91 0,12.66 0,12.38c0,-0.28 0.11,-0.53 0.29,-0.71C3.34,8.78 7.46,7 12,7s8.66,1.78 11.71,4.67c0.18,0.18 0.29,0.43 0.29,0.71 0,0.28 -0.11,0.53 -0.29,0.71l-2.48,2.48c-0.18,0.18 -0.43,0.29 -0.71,0.29 -0.27,0 -0.52,-0.11 -0.7,-0.28 -0.79,-0.74 -1.69,-1.36 -2.67,-1.85 -0.33,-0.16 -0.56,-0.5 -0.56,-0.9v-3.1C15.15,9.25 13.6,9 12,9z"
    }
}
