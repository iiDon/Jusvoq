package app.jusvoq.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchPromptTest {
    @Test fun requiresExactOwner() {
        assertTrue(isController("com.google.android.permissioncontroller"))
        assertTrue(isController("com.android.permissioncontroller"))
        assertFalse(isController("com.android.permissioncontroller.fake"))
        assertFalse(isController(null))
    }

    @Test fun onlyExactNotificationRequestForThisApp() {
        val expected = "Allow Notes to send you notifications?"
        val template = "Allow <b>%1\$s</b> to send you notifications?"
        assertTrue(matchesNotification(expected, notificationText(template, "Notes")))
        assertFalse(matchesNotification(expected, notificationText(expected, "Other")))
        assertTrue(matchesNotification(expected, expected))
        assertFalse(matchesNotification("Allow Notes to access your contacts?", expected))
        assertFalse(matchesNotification("Allow Other Notes to send you notifications?", expected))
        assertFalse(matchesNotification("Allow", expected))
        assertFalse(matchesNotification("", ""))
        assertTrue(matchesNotification("السماح لـ\u2066Notes\u2069 بإرسال إشعارات؟", "السماح لـNotes بإرسال إشعارات؟"))
    }
}
