package app.era.android

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.era.brain.Pauses
import app.era.wallet.EraSql

/** Quick-settings tile "Pause watching for 1 h" (PLAN §8F). Tapping again resumes. */
class PauseTile : TileService() {
    private fun sql() = EraSql((application as EraApp).db)

    override fun onStartListening() = refresh()

    override fun onClick() {
        val now = System.currentTimeMillis()
        runCatching { if (Pauses.until(sql(), Pauses.ALL, now) != null) Pauses.resume(sql(), Pauses.ALL) else Pauses.pause(sql(), Pauses.ALL, now + 3_600_000) }
        refresh()
    }

    private fun refresh() {
        val paused = runCatching { Pauses.until(sql(), Pauses.ALL, System.currentTimeMillis()) != null }.getOrDefault(false)
        qsTile?.apply {
            state = if (paused) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = if (paused) "ERA paused" else "Pause ERA 1 h"
            updateTile()
        }
    }
}
