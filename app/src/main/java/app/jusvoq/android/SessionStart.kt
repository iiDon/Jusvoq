package app.jusvoq.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

/** What to do when something outside the app asks for a session. No Android types, so it can be tested. */
internal object StartRules {
    enum class Missing { Model, Microphone, ScreenAccess }
    enum class Step { Start, AskUnlock, OpenApp, Keep }

    /** The first unfinished setup step, in the order Home shows them. */
    fun missing(model: Boolean, microphone: Boolean, screenAccess: Boolean): Missing? = when {
        !model -> Missing.Model
        !microphone -> Missing.Microphone
        !screenAccess -> Missing.ScreenAccess
        else -> null
    }

    /** [trusted] is false when any other app could have sent the request. Then it only opens the app. */
    fun next(trusted: Boolean, active: Boolean, locked: Boolean, missing: Missing?): Step = when {
        !trusted -> Step.OpenApp
        active -> Step.Keep
        locked -> Step.AskUnlock
        missing != null -> Step.OpenApp
        else -> Step.Start
    }
}

/** The one way to start a session, for the Start button and for everything outside the app. */
internal object SessionStart {
    /** [server] is the emulator's test server, which needs no key. */
    fun hasModel(p: Prefs, server: String? = null) = server != null ||
        if (p.provider == CHATGPT) p.chatGpt.state.value.status == PlanStatus.Ready else p.providerKey.isNotEmpty()

    fun missing(c: Context, server: String? = null) = StartRules.missing(
        model = hasModel(Prefs(c), server),
        microphone = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        screenAccess = Call.state.value.controlReady,
    )

    /** Starts unless a session is running or something is missing. Returns what is missing. */
    fun start(c: Context, server: String? = null): StartRules.Missing? {
        val missing = missing(c, server)
        if (missing == null && !Call.active) CallService.start(c, server)
        return missing
    }
}
