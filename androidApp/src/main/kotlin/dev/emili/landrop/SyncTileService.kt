package dev.emili.landrop

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: one swipe pulls whatever the desktop queued. */
class SyncTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "LanDrop sync"
            updateTile()
        }
    }

    override fun onClick() = Sync.now(this, manual = true)
}
