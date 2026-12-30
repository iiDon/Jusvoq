package app.jusvoq.notifydemo

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Asks for notification access a short time after a screen reader first looks at its title, like
 * an app whose permission request follows its first frame. Counting from the first read keeps the
 * request after the launch tool's own settling, however slow the emulator is. The delay is
 * [DELAY] ms, or the number in the file "delay" in this app's files folder.
 *
 * The "Mark" button counts presses, so a test can tell whether a press reached this screen or was
 * held back by the prompt. Nothing here stores or sends data.
 */
class NotifyDemo : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var quiet = false
    private var scheduled = false
    private var asked = false
    private var marks = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A test starts the process once without a request, so the next launch is a warm one.
        quiet = intent.getBooleanExtra("quiet", false)
        val status = TextView(this).apply { text = "Marks: 0"; textSize = 24f }
        val mark = Button(this).apply {
            text = "Mark"
            setOnClickListener {
                marks++
                status.text = "Marks: $marks"
                Log.d(TAG, "mark $marks ${SystemClock.elapsedRealtimeNanos()}")
            }
        }
        val title = TextView(this).apply {
            text = "Notify Demo"
            textSize = 28f
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    firstRead()
                }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(title)
            addView(status)
            addView(mark)
        })
    }

    override fun onResume() {
        super.onResume()
        // Android 13 returns here after an answer. Once granted, asking again would answer itself forever.
        scheduled = quiet || asked
        quiet = false
    }

    private fun firstRead() {
        if (scheduled) return
        scheduled = true
        val delay = runCatching { File(filesDir, "delay").readText().trim().toLong() }.getOrDefault(DELAY)
        handler.postDelayed({
            asked = true
            Log.d(TAG, "requested ${SystemClock.elapsedRealtimeNanos()}")
            requestPermissions(arrayOf(POST_NOTIFICATIONS), 1)
        }, delay)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        val granted = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        Log.d(TAG, "answered granted=$granted ${SystemClock.elapsedRealtimeNanos()}")
    }

    override fun onPause() {
        // The prompt took the screen. A press logged after this was sent behind it.
        Log.d(TAG, "paused ${SystemClock.elapsedRealtimeNanos()}")
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "NotifyDemo"
        const val DELAY = 450L
    }
}
