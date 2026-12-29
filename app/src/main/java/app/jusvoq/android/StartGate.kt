package app.jusvoq.android

import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An invisible screen that starts a session and closes. Android 14 and later give a service the microphone only
 * when the app is in front, so the tile and the shortcut cannot start it directly.
 * It never reads the intent: nothing the sender puts there can change what happens.
 */
abstract class StartGate : Activity() {
    /** Whether only the user, through the system, can have opened this screen. */
    protected abstract val trusted: Boolean

    private val scope = MainScope()
    private var resumed = false
    private var asked = false
    private var unlocked = false
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        proceed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        asked = false
        proceed()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        proceed()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun proceed() {
        if (done) return
        val keyguard = getSystemService(KeyguardManager::class.java)
        // After asking, only Android's answer counts. Unlocking the phone later for another reason must not start a session.
        val locked = if (asked) !unlocked else keyguard.isKeyguardLocked
        when (StartRules.next(trusted, Call.active, locked, SessionStart.missing(this))) {
            StartRules.Step.Keep -> close()
            StartRules.Step.OpenApp -> openApp()
            StartRules.Step.AskUnlock -> if (!asked) askUnlock(keyguard)
            StartRules.Step.Start -> if (resumed) start()
        }
    }

    private fun askUnlock(keyguard: KeyguardManager) {
        asked = true
        unlocked = false
        // In case Android never answers: an invisible screen must not stay behind the lock screen.
        scope.launch {
            delay(UNLOCK_MS)
            if (!done) close()
        }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                unlocked = true
                proceed()
            }
            override fun onDismissCancelled() = close()
            override fun onDismissError() = close()
        })
    }

    private fun start() {
        done = true
        val before = Call.state.value.error
        val started = try {
            SessionStart.start(this) == null
        } catch (_: IllegalStateException) {
            false // Android refused the service. The app's own button can try again.
        }
        if (!started) return openApp()
        // Stay in front until the service holds the microphone. This normally takes a few milliseconds.
        scope.launch {
            withTimeoutOrNull(START_MS) { Call.state.first { it.phase != Phase.Idle || it.error !== before } }
            // The app shows why the session did not start.
            if (Call.active) close() else openApp()
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        close()
    }

    private fun close() {
        done = true
        finishAndRemoveTask()
    }

    private companion object {
        const val UNLOCK_MS = 30_000L
        const val START_MS = 3_000L
    }
}

/** For the tile and the launcher shortcut. Not exported: Android opens it for them in this app's name. */
class StartActivity : StartGate() {
    override val trusted get() = true
}

/**
 * For the phone's assistant key. It has to be exported, so any app can open it. Until the user makes Jusvoq
 * the default assistant it only opens the app.
 */
class AssistActivity : StartGate() {
    override val trusted get() = isAssistant(this)
}

internal fun isAssistant(c: android.content.Context) =
    c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
