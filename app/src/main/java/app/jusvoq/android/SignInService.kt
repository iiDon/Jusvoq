package app.jusvoq.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the app awake while the user signs in to ChatGPT in the browser. Android freezes an app in the background
 * within seconds, and a frozen app cannot answer the browser. Android ends this kind of service after about three
 * minutes. The sign-in itself goes on: a redirect that arrives later waits until the app is opened.
 */
class SignInService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = Prefs(this)
        try {
            ServiceCompat.startForeground(this, 2, notification(prefs.english),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            prefs.chatGpt.state.first { !it.working }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(english: Boolean): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("signin", if (english) "ChatGPT sign-in" else "تسجيل الدخول إلى ChatGPT", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "signin").setSmallIcon(R.drawable.ic_dive)
            .setContentTitle(if (english) "Signing in to ChatGPT" else "جارٍ تسجيل الدخول إلى ChatGPT")
            .setContentText(if (english) "Finish in your browser. Tap to return to Jusvoq." else "أكمل من المتصفح. اضغط للعودة إلى Jusvoq.")
            .setOngoing(true).setContentIntent(open).build()
    }
}

/** Opens the sign-in page in the user's own browser. A WebView could read the password, and OpenAI refuses it. */
internal class SystemBrowser(private val context: Context, private val english: Boolean) : PlanBrowser {
    override val page = returnPage(context.packageName, english)

    override suspend fun open(url: String): Boolean = withContext(Dispatchers.Main) {
        // While the app is still in front, or Android will not allow it.
        runCatching { context.startForegroundService(Intent(context, SignInService::class.java)) }
        try {
            context.startActivity(browse(url))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** The selector picks a browser even when another app offers to open the address, as ChatGPT does for OpenAI. */
internal fun browse(url: String) = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
        selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    }

/** What the browser shows after the redirect. It cannot know yet whether the sign-in succeeded, so it does not say so. */
internal fun returnPage(packageName: String, english: Boolean): String {
    val title = if (english) "Return to Jusvoq" else "ارجع إلى Jusvoq"
    val text = if (english) "Jusvoq is finishing your sign-in. You can close this page." else "يكمل Jusvoq تسجيل دخولك الآن. تقدر تغلق هذه الصفحة."
    return """<!doctype html><html lang="${if (english) "en" else "ar"}" dir="${if (english) "ltr" else "rtl"}"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>$title</title><style>
:root{color-scheme:light dark}body{font:1.1rem/1.6 system-ui,sans-serif;margin:0;min-height:90vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:1rem;padding:1.5rem;text-align:center}
a{background:#1254df;color:#fff;text-decoration:none;font-weight:700;padding:1rem 2rem;border-radius:2rem}</style></head>
<body><p>$text</p><a href="$packageName://signed-in">$title</a></body></html>"""
}
