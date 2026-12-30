package app.jusvoq.android

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** The call island, captions and the dot that shows where the agent presses. */
@SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
class Overlay(private val context: PhoneControl) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var stage: Board? = null
    private var island: Island? = null

    private fun params(w: Int, h: Int, extra: Int = 0) = LayoutParams(
        w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra, PixelFormat.TRANSLUCENT,
    ).apply {
        // Start at the real top-left pixel, so drawings land exactly on what they mark.
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun round(color: Int, radius: Int) =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun button(text: String, color: Int, onClick: () -> Unit) = Button(context).apply {
        isAllCaps = false
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        minWidth = dp(64)
        setPadding(dp(14), 0, dp(14), 0)
        backgroundTintList = null
        background = round(color, 24)
        setOnClickListener { onClick() }
    }

    /** The bound service supplies the window token. Never queue attachment past unbind. */
    fun show(): Boolean {
        if (PhoneControl.instance !== context || context.overlay !== this || !Call.active) return false
        if (island != null) return true
        return attachOverlay(rollback = { hide(immediate = true) }) {
            stage = Board(context).also {
                val flags = LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_KEEP_SCREEN_ON or LayoutParams.FLAG_LAYOUT_NO_LIMITS
                wm.addView(it, params(-1, -1, flags))
                it.pointerHidden = MainActivity.alone
            }
            val controls = Island(context, wm) { e ->
                // The agent's own presses also arrive here, but not as a finger or a pen.
                val person = e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER || e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS
                if (person && PhoneControl.instance?.gesturing == false) {
                    // At once: during the wait below the watch could still answer a permission prompt for the user.
                    LaunchWatch.cancelCurrent()
                    val at = e.eventTime
                    // Sending, scrolling or typing in our own app is not taking the phone over. Its Stop button is.
                    val inside = MainActivity.focused && MainActivity.alone
                    // Wait a moment: our own cards report their touches separately, in any order.
                    main.postDelayed({ if (takesOver(at, ownTouch, inside, asking)) CallService.userTouched() }, 100)
                }
            }
            island = controls
            controls.onBottom = { bottom ->
                stage?.captionTop = bottom
                main.post(::moveAnswer)
            }
            controls.show(MainActivity.visible)
            controls.render(Call.state.value)
        }
    }

    fun syncVisibility() {
        island?.setSessionVisible(MainActivity.visible)
        stage?.pointerHidden = MainActivity.alone
        showCaption(Call.state.value)
    }

    private fun detach(view: View) {
        // Android may already have removed it on token revocation.
        runCatching { wm.removeViewImmediate(view) }
    }

    fun hide(immediate: Boolean = false) {
        closeAnswer()
        island?.let { i -> if (immediate) detach(i) else i.hide { detach(i) } }
        island = null
        stage?.let(::detach)
        stage = null
    }

    fun render(s: CallState) {
        main.post {
            island?.render(s)
            showCaption(s)
        }
    }

    /** The assistant's reply under the island. Not twice when the answer card already has the same words. */
    private fun showCaption(s: CallState) {
        if (s.caption.isEmpty()) answerWords = ""
        val repeated = s.caption.isNotEmpty() && s.caption in answerWords
        stage?.caption(s.caption, s.phase == Phase.Speaking, s.silent || repeated || MainActivity.visible, s.captionSites, english)
        moveAnswer()
    }

    fun point(x: Int, y: Int) { main.post { stage?.point(x.toFloat(), y.toFloat()) } }

    fun drag(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) {
        main.post { stage?.drag(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms) }
    }

    suspend fun setTouchable(on: Boolean) = withContext(NonCancellable + Dispatchers.Main) {
        val v = island ?: return@withContext
        val p = v.params
        p.flags = if (on) p.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(v, p)
        if (!on) delay(50) // let the window manager apply it before the touch lands
    }

    /** A drawing, or the written answer card. */
    suspend fun draw(ink: Ink, places: List<Place>, things: List<Rect> = emptyList()) = withContext(Dispatchers.Main) {
        val board = stage ?: throw ActionFailed("drawing works only during a call")
        if (ink.shape == "answer") {
            showAnswer(ink.text)
        } else {
            board.obstacles = things
            board.draw(ink, places)
            if (ink.shape == "clear") closeAnswer()
        }
        placeAnswer()
    }

    private var ownTouch = 0L // last touch on one of our cards or in our app
    fun ours(at: Long) { ownTouch = at }
    private var asking = 0 // open questions
    private var answer: LinearLayout? = null
    private var answerParams: LayoutParams? = null
    private var answerWords = "" // of the last card, also after it closed
    private var captionRoom = 0 // the card moves down for a caption, but not back under a finger

    private fun closeAnswer() {
        captionRoom = 0
        answer?.let(::detach)
        answer = null
    }

    private fun showAnswer(text: String) {
        closeAnswer()
        val rtl = text.firstOrNull { it.isLetter() }?.let { Character.getDirectionality(it) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } == true
        val screen = wm.maximumWindowMetrics.bounds
        val words = TextView(context).apply {
            this.text = Markdown.render(text)
            textSize = 16f
            setTextColor(Color.WHITE)
            setLineSpacing(dp(4).toFloat(), 1f)
            textDirection = if (rtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
        }
        val width = screen.width() - dp(24)
        words.measure(
            View.MeasureSpec.makeMeasureSpec(width - dp(32), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED
        )
        val view = object : LinearLayout(context) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                ownTouch = e.eventTime
                return super.dispatchTouchEvent(e)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = round(PanelColors.ANSWER, 24)
            setPadding(dp(16), dp(16), dp(16), dp(8))
            val scroll = ScrollView(context).apply { addView(words) }
            addView(scroll, LinearLayout.LayoutParams(-1, minOf(words.measuredHeight, screen.height() * 36 / 100)))
            addView(button(if (rtl) "تم" else "Done", PanelColors.BUTTON) { closeAnswer() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        val p = params(width, -2)
        if (!attachOverlay(rollback = { detach(view) }) { wm.addView(view, p) }) {
            throw ActionFailed("Answer window unavailable")
        }
        answer = view
        answerParams = p
        answerWords = Call.plain(text)
        showCaption(Call.state.value)
    }

    /** The card opens at the top, or at the bottom when a drawing is there, unless the bottom has more. */
    private fun placeAnswer() {
        val v = answer ?: return
        val p = answerParams ?: return
        val top = stage?.marksIn(0f, 0.45f).let { it == null || it == 0 || it < (stage?.marksIn(0.55f, 1f) ?: 0) }
        p.gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        p.y = if (top) -1 else dp(32) // -1: moveAnswer sets it
        if (top) moveAnswer() else update(v, p)
    }

    /** Keeps a card at the top below the island and the caption. */
    private fun moveAnswer() {
        val v = answer ?: return
        val p = answerParams ?: return
        if (p.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.TOP) return
        captionRoom = maxOf(captionRoom, stage?.captionHeight?.toInt() ?: 0)
        val y = (island?.bottom ?: 0f).toInt() + dp(12) + captionRoom
        if (p.y == y) return
        p.y = y
        update(v, p)
    }

    private fun update(v: View, p: LayoutParams) {
        try {
            wm.updateViewLayout(v, p)
        } catch (_: RuntimeException) {
            // Android removed the window on token revocation.
        }
    }

    private val english get() = Prefs(context).english

    suspend fun confirm(what: String) = if (english)
        question("Allow this sensitive action?", what, "Allow", "Decline")
    else question("السماح بهذه الخطوة الحساسة؟", what, "اسمح", "ارفض")

    suspend fun confirmSend(what: String) = if (english)
        question("Send now?", what, "Send", "Cancel")
    else question("إرسال الآن؟", what, "أرسل", "إلغاء")

    /** The agent's own actions wait while this is open, so it can never answer itself. */
    private suspend fun question(
        title: String, what: String, allow: String, refuse: String, seconds: Int = 30,
    ): Boolean = withContext(Dispatchers.Main) {
        if (!Call.active || PhoneControl.instance !== context || context.overlay !== this@Overlay || island == null)
            return@withContext false
        var card: View? = null
        asking++
        try {
            withTimeoutOrNull(seconds * 1000L) {
                suspendCancellableCoroutine { cont ->
                    var answered = false
                    fun answer(v: Boolean) { if (!answered) { answered = true; cont.resume(v) } }
                    val row = LinearLayout(context).apply {
                        addView(button(allow, PanelColors.ALLOW) { answer(true) }, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(
                            button(refuse, PanelColors.BUTTON) { answer(false) },
                            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) },
                        )
                    }
                    val view = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = if (english) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
                        background = round(PanelColors.QUESTION, 24)
                        setPadding(dp(20), dp(20), dp(20), dp(20))
                        val words = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(TextView(context).apply { text = title; textSize = 18f; setTextColor(Color.WHITE) })
                            addView(TextView(context).apply {
                                text = what
                                textSize = 15f
                                setTextColor(PanelColors.SECONDARY_TEXT)
                                setPadding(0, dp(8), 0, dp(16))
                            })
                        }
                        // On a short screen or with large text the words scroll. The two answers always stay in view.
                        addView(ScrollView(context).apply { addView(words) }, LinearLayout.LayoutParams(-1, -2, 1f))
                        addView(row)
                    }
                    val width = wm.maximumWindowMetrics.bounds.width() - dp(32)
                    val shown = attachOverlay(rollback = { detach(view) }) {
                        wm.addView(view, params(width, -2).apply { gravity = Gravity.CENTER })
                    }
                    if (shown) card = view else answer(false)

                }
            } ?: false
        } finally {
            main.postDelayed({ asking-- }, 300) // the answering touch itself is still on its way
            card?.let(::detach)
        }
    }
}

/** Did the user touch another app at [at]? Then the agent must let go. [inside]: our own app had the screen then. */
internal fun takesOver(at: Long, ownTouch: Long, inside: Boolean, asking: Int) = !inside && asking == 0 && ownTouch < at

/** WindowManager can reject a revoked token even before unbind reaches the main thread. */
internal inline fun attachOverlay(rollback: () -> Unit, attach: () -> Unit): Boolean =
    try {
        attach()
        true
    } catch (_: RuntimeException) {
        rollback()
        false
    }
