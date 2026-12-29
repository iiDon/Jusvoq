package app.jusvoq.android

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** Turning on the accessibility service: finds the closest settings page and notices a service that never started. */
internal object AccessSetup {
    /** Not a public API: Samsung's list of installed services. Used only when a system app answers it. */
    private const val SAMSUNG_SERVICES = "com.samsung.accessibility.installed_service"
    // Not public either: AOSP Settings scrolls to this row and highlights it. Other settings apps ignore it.
    private const val ROW = ":settings:fragment_args_key"
    private const val ARGS = ":settings:show_fragment_args"
    private const val RETURN_MS = 5 * 60_000L

    /** Android needs a moment to start the service after the app opens or is updated. */
    const val GRACE_MS = 4_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var pages = emptySet<String>()
    private var openedAt = 0L

    /** Is the service in this value of Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES? */
    fun listed(setting: String?, app: String, service: String) = setting.orEmpty().split(':').any {
        val name = it.substringAfter('/', "")
        it.substringBefore('/') == app && (if (name.startsWith('.')) app + name else name) == service
    }

    /** On in system settings. AccessibilityManager lists only services that are running, so it cannot tell. */
    fun enabled(c: Context) = listed(
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        c.packageName, PhoneControl::class.java.name,
    )

    fun open(c: Context) {
        val standard = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        val row = "${c.packageName}/${PhoneControl::class.java.name}"
        val highlighted = Intent(standard).putExtra(ROW, row).putExtra(ARGS, Bundle().apply { putString(ROW, row) })
        val samsung = samsungPage(c)
        val opened = listOfNotNull(samsung, highlighted, standard, Intent(Settings.ACTION_SETTINGS))
            .any { page -> runCatching { c.startActivity(page) }.isSuccess }
        if (!opened) return
        pages = setOfNotNull("com.android.settings", samsung?.component?.packageName,
            standard.resolveActivity(c.packageManager)?.packageName)
        openedAt = SystemClock.elapsedRealtime()
    }

    /** Any app could declare this action, so only a system app's open page counts. */
    private fun samsungPage(c: Context): Intent? {
        val page = Intent(SAMSUNG_SERVICES)
        val found = c.packageManager.resolveActivity(page, 0)?.activityInfo ?: return null
        val system = found.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
        return if (system && found.exported && found.permission == null) page.setClassName(found.packageName, found.name) else null
    }

    /** The user came back by themselves. */
    fun returned() { openedAt = 0L }

    /**
     * Brings the user back once the service starts. Android officially lets an app with a bound
     * accessibility service open its own screen. Only from the page [open] showed: never over another app.
     */
    fun connected(service: PhoneControl, tries: Int = 4) {
        if (openedAt == 0L) return
        main.postDelayed({
            val waiting = openedAt != 0L && SystemClock.elapsedRealtime() - openedAt < RETURN_MS
            if (!waiting || MainActivity.visible || PhoneControl.instance !== service) return@postDelayed
            val front = service.rootInActiveWindow?.packageName?.toString()
            if (front == null) {
                if (tries > 1) connected(service, tries - 1)
            } else if (front in pages) {
                returned()
                try {
                    service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: RuntimeException) {
                    // Refused by this phone: the user goes back themselves.
                }
            }
        }, 500)
    }
}

/** True when the service is on in system settings but Android has not started it. */
@Composable
internal fun accessStuck(connected: Boolean, resumes: Int): Boolean {
    val c = LocalContext.current
    var changes by remember { mutableIntStateOf(0) }
    var stuck by remember { mutableStateOf(false) }
    DisposableEffect(c) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { changes++ }
        }
        c.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
        onDispose { c.contentResolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(connected, resumes, changes) {
        if (connected || !AccessSetup.enabled(c)) stuck = false
        else if (!stuck) {
            delay(AccessSetup.GRACE_MS)
            stuck = AccessSetup.enabled(c)
        }
    }
    return stuck && !connected
}
