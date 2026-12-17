package app.jusvoq.android

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal fun isController(pkg: CharSequence?) = when (pkg?.toString()) {
    "com.android.permissioncontroller", "com.google.android.permissioncontroller" -> true
    else -> false
}

internal fun PhoneControl.notificationPending(target: String): Boolean {
    if (Build.VERSION.SDK_INT < 33) return false
    return try {
        packageManager.checkPermission(POST_NOTIFICATIONS, target) != PackageManager.PERMISSION_GRANTED &&
            packageManager.getPackageInfo(target, PackageManager.GET_PERMISSIONS)
                .requestedPermissions?.contains(POST_NOTIFICATIONS) == true
    } catch (_: PackageManager.NameNotFoundException) { false }
}

/**
 * Whether the next action must stop for a prompt. [watchLeft] is the late-prompt watch's answer
 * and [controllerInFront] says the permission controller is readable. [hiddenPrompt] covers a
 * window Android hides from accessibility, only for the first action after a launch whose
 * notification permission is still pending: it is probably that request but cannot be verified.
 */
internal fun promptStillInFront(watchLeft: Boolean, controllerInFront: Boolean, hiddenPrompt: Boolean) =
    (watchLeft && controllerInFront) || hiddenPrompt

/** A late prompt on the screen this long after the app's content first appeared is still watched for. */
internal const val LATE_PROMPT_MS = 700L

/** When the first action after a launch whose notification permission is pending may run. */
internal fun firstActionUntil(firstContent: Long?, settled: Long) =
    (firstContent ?: settled) + LATE_PROMPT_MS + PROMPT_SEEN_LAG_MS

/** Charge the launch settling time against the same observation window. */
internal class LaunchWindow(start: Long, firstContent: Long? = null) {
    private val end = start + 1200L
    // Keep one final observation after a 650 ms delayed prompt. A controller
    // already in front still gets the original deadline for verification.
    private val pollUntil = firstContent?.let { it + LATE_PROMPT_MS } ?: end

    fun open(now: Long) = now < end
    fun pollDelay(now: Long) = (pollUntil - now).coerceIn(0L, 75L)
}

/** The Android side of the late-prompt watch, bound to the session that launched the app. */
internal class PromptScreen(
    private val control: PhoneControl, private val label: String, private val target: String,
    private val session: SessionAccess,
) : LaunchScreen {
    private val prefs = Prefs(control)

    override fun now() = SystemClock.uptimeMillis()
    override suspend fun sleep(ms: Long) = delay(ms)
    override fun live() = Call.active && Call.access === session && !control.isLocked()
    override fun permitted() = live() && !prefs.guide && prefs.autoAllowNotifications
    override fun front() = control.rootInActiveWindow?.packageName?.toString()

    override suspend fun allow(window: LaunchWindow, touch: (() -> Boolean) -> Boolean) {
        with(control) {
            val root = rootInActiveWindow ?: return
            val owner = root.packageName?.toString() ?: return
            if (!isController(owner) || verifiedButton(root, owner, label) == null) return
            val behind = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }.mapNotNull { it.root?.packageName?.toString() }
                .firstOrNull { it != owner }
            if (behind != target || !notificationPending(target)) return
            // The controller can reuse one window and button for successive permissions.
            val fresh = rootInActiveWindow ?: return
            if (fresh.windowId != root.windowId || fresh.packageName != owner || !fresh.refresh()) return
            val button = verifiedButton(fresh, owner, label) ?: return
            currentCoroutineContext().ensureActive()
            val clicked = touch {
                permitted() && window.open(now()) && notificationPending(target) &&
                    button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            if (clicked) {
                repeat(20) {
                    delay(60)
                    if (rootInActiveWindow?.packageName == target && !notificationPending(target)) return
                }
            }
        }
    }
}

@Suppress("DiscouragedApi") // The resource belongs to Android's controller, not this APK.
private fun PhoneControl.verifiedButton(
    root: AccessibilityNodeInfo, owner: String, label: String
): AccessibilityNodeInfo? {
    val resources = try {
        val info = packageManager.getApplicationInfo(owner, 0)
        if (info.flags and ApplicationInfo.FLAG_SYSTEM == 0) return null
        packageManager.getResourcesForApplication(info)
    } catch (_: PackageManager.NameNotFoundException) { return null }
    // Android's own localized template, never a substring or a model-supplied translation.
    val namespace = "com.android.permissioncontroller"
    val template = resources.getIdentifier("permgrouprequest_notifications", "string", namespace)
    if (template == 0) return null
    fun field(id: String) = root.findAccessibilityNodeInfosByViewId("$namespace:id/$id")
        .singleOrNull { it.isVisibleToUser && it.packageName == owner && it.windowId == root.windowId }
    val message = field("permission_message")?.text ?: return null
    if (!matchesNotification(message.toString(), notificationText(resources.getString(template), label))) return null
    return field("permission_allow_button")?.takeIf { it.isEnabled && it.isClickable }
}

internal fun notificationText(template: String, label: String): String {
    // Some controller versions retain literal bold tags in the template.
    val plain = template.replace("<b>", "").replace("</b>", "")
    return if (plain.contains("%1\$s")) plain.replace("%1\$s", label) else ""
}

internal fun String.withoutBidiMarks() =
    filterNot { it == '\u200e' || it == '\u200f' || it in '\u2066'..'\u2069' }

internal fun matchesNotification(actual: String, expected: String) =
    expected.isNotBlank() && actual.withoutBidiMarks() == expected.withoutBidiMarks()
