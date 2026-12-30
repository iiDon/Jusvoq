package app.jusvoq.android

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * Debug emulator only: one device clock from the final words to the page the user asked for.
 * It logs event names and times for tools/speech_timing.py, never words, labels or screen contents.
 */
internal object StepTrace {
    private const val CHECK_MS = 50L
    private const val GIVE_UP_MS = 8_000L

    private class Watch(val control: PhoneControl, val app: String, val label: String, val before: Int) {
        var until = 0L // set at the dispatch: nothing is looked at before it
        var changed = false
    }

    private val on get() = BuildConfig.DEBUG && android.os.Build.HARDWARE == "ranchu"
    private val worker by lazy { Handler(HandlerThread("step-trace").apply { start() }.looper) }
    @Volatile private var watch: Watch? = null

    fun mark(event: String) {
        if (on) android.util.Log.d("JusvoqTiming", "$event ${SystemClock.elapsedRealtimeNanos()}")
    }

    /** Remembers the screen as it is now. False when it is unreadable or already shows [label] in [app]. */
    fun watch(control: PhoneControl, app: String, label: String): Boolean {
        watch = null
        if (!on) return false
        val before = control.traceLook() ?: return false
        if (control.traceShows(app, label)) return false
        watch = Watch(control, app, label, before)
        return true
    }

    /** The first action of a request is about to run. */
    fun dispatched() {
        if (!on) return
        mark("dispatch")
        val w = watch ?: return
        worker.post {
            if (w.until == 0L) w.until = SystemClock.uptimeMillis() + GIVE_UP_MS
            look.run()
        }
    }

    /** Something on the screen reported a change. */
    fun screenEvent() {
        if (!on || watch == null) return
        worker.removeCallbacks(look)
        worker.post(look)
    }

    private val look = object : Runnable {
        override fun run() {
            worker.removeCallbacks(this)
            val w = watch ?: return
            if (w.until == 0L) return
            if (!w.changed) w.control.traceLook(w.app)?.takeIf { it != w.before }?.let {
                w.changed = true
                mark("changed")
            }
            if (w.changed && w.control.traceShows(w.app, w.label)) {
                mark("verified")
                watch = null
            } else if (SystemClock.uptimeMillis() < w.until) worker.postDelayed(this, CHECK_MS) else watch = null
        }
    }
}
