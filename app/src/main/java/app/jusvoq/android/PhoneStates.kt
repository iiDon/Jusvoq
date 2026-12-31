package app.jusvoq.android

import android.app.NotificationManager
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.location.LocationManager
import android.os.PowerManager
import android.provider.Settings

/**
 * The state of common settings as Android reports it to every app, without a permission. This is the only proof of a change:
 * a press on a Settings switch can be accepted and ignored.
 */
internal class PhoneStates(private val context: Context) {
    private fun global(name: String) = Settings.Global.getInt(context.contentResolver, name, -1).takeIf { it >= 0 }
    private fun system(name: String) = Settings.System.getInt(context.contentResolver, name, -1).takeIf { it >= 0 }

    /** Null when Android does not say, or this phone keeps it somewhere else. */
    fun of(way: Way): Boolean? = try {
        when (way) {
            // 0 off, 1 on, 2 on during airplane mode, 3 off because of it.
            Way.WIFI -> global(Settings.Global.WIFI_ON)?.let { it == 1 || it == 2 }
            Way.BLUETOOTH -> global(Settings.Global.BLUETOOTH_ON)?.let { it == 1 || it == 2 }
            Way.AIRPLANE -> global(Settings.Global.AIRPLANE_MODE_ON)?.let { it == 1 }
            Way.AUTO_ROTATE -> system(Settings.System.ACCELEROMETER_ROTATION)?.let { it == 1 }
            Way.DARK_MODE -> when (context.getSystemService(UiModeManager::class.java).nightMode) {
                UiModeManager.MODE_NIGHT_YES -> true
                UiModeManager.MODE_NIGHT_NO -> false
                // On a schedule: what the screen shows now.
                else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            }
            Way.DND -> when (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> null
                NotificationManager.INTERRUPTION_FILTER_ALL -> false
                else -> true
            }
            Way.BATTERY_SAVER -> context.getSystemService(PowerManager::class.java).isPowerSaveMode
            Way.LOCATION -> context.getSystemService(LocationManager::class.java).isLocationEnabled
            // Android has no public answer without a permission. The switch on the page is the proof.
            Way.NIGHT_LIGHT, Way.NOTIFICATIONS, Way.MOBILE_DATA -> null
        }
    } catch (_: RuntimeException) { null }

    val light: Int? get() = try {
        if (system(Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) null
        else system(Settings.System.SCREEN_BRIGHTNESS)
    } catch (_: RuntimeException) { null }
}
