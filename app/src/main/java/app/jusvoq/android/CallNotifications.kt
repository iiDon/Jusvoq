package app.jusvoq.android

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight

/** Optional, including when the microphone is already granted and setup has disappeared. */
@Composable
internal fun CallNotifications(resumes: Int) {
    val ctx = LocalContext.current
    val activity = LocalActivity.current
    var unsuccessfulRequests by rememberSaveable { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        unsuccessfulRequests = if (it) 0 else unsuccessfulRequests + 1
        refresh++
    }
    val enabled = remember(resumes, refresh) {
        val manager = ctx.getSystemService(NotificationManager::class.java)
        manager.areNotificationsEnabled() &&
            manager.getNotificationChannel("call")?.importance != NotificationManager.IMPORTANCE_NONE
    }
    Text(tr("Call notifications • Optional", "إشعارات المكالمة • اختيارية"), fontWeight = FontWeight.SemiBold)
    Note(tr("Reopen or end a call from the notification. Calls work without it.",
        "ارجع للمكالمة أو أنهِها من الإشعار. تعمل المكالمات بدونه."))
    val canAsk = Build.VERSION.SDK_INT >= 33 &&
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
        !needsPermissionSettings(false, unsuccessfulRequests,
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
    TextButton(onClick = {
        if (canAsk) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        else runCatching {
            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
        }.onFailure { ctx.appInfo() }
    }) {
        Text(when {
            enabled -> tr("Manage notifications", "إدارة الإشعارات")
            canAsk -> tr("Enable notifications", "تفعيل الإشعارات")
            else -> tr("Notification settings", "إعدادات الإشعارات")
        })
    }
}
