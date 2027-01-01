package app.colors.tuner.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.colors.tuner.data.Method
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.EngineState
import app.colors.tuner.engine.Su

/** Quick Settings switch. */
class FilterTileService : TileService() {
    override fun onStartListening() = refresh(EngineState.flow.value.running)

    override fun onClick() {
        val running = EngineState.flow.value.running
        if (running) {
            EffectService.stop(this)
            refresh(false)
            return
        }
        val method = Settings.get(this).config.value.method
        val capture = method == Method.Live || (method == Method.Auto && !Su.present)
        if (!capture) {
            Startup.start(applicationContext)
        } else {
            val intent = Intent(this, CaptureConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 3, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
        refresh(true)
    }

    private fun refresh(on: Boolean) {
        qsTile?.apply {
            state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
