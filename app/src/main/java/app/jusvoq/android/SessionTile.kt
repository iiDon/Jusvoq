package app.jusvoq.android

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The Quick Settings tile: starts a session, or ends the running one. */
class SessionTile : TileService() {
    private val scope = MainScope()
    private var watching: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        watching?.cancel()
        watching = scope.launch {
            Call.state.map { it.phase != Phase.Idle }.distinctUntilChanged().collect(::show)
        }
    }

    override fun onStopListening() {
        watching?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(active: Boolean) {
        val tile = qsTile ?: return
        val english = Prefs(this).english
        val status = if (active) { if (english) "Tap to end" else "اضغط للإنهاء" }
            else if (english) "Tap to talk" else "اضغط للكلام"
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        tile.subtitle = status
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (Call.active) CallService.stop(this) else open()
    }

    /** Android asks for the unlock first when the phone is locked, and [StartGate] checks it again. */
    @SuppressLint("StartActivityAndCollapseDeprecated") // The older form is used only before Android 14.
    private fun open() {
        val start = Intent(this, StartActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, start, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(start)
        }
    }
}
