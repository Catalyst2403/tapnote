package com.tapnote.trigger

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.tapnote.data.TriggerSource
import com.tapnote.recorder.RecorderBus
import com.tapnote.recorder.RecorderService

/** Quick Settings tile: tap to start/stop (FR-4). */
class RecordTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val recording = RecorderBus.busy
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "TapNote"
        tile.subtitle = if (recording) "Recording" else "Record"
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (RecorderBus.serviceRunning &&
            RecorderService.send(this, RecorderService.ACTION_TOGGLE, TriggerSource.PHONE, "quick settings tile")
        ) {
            qsTile?.let { it.state = if (RecorderBus.busy) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE; it.updateTile() }
            return
        }
        val i = Intent(this, LaunchTriggerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(RecorderService.EXTRA_TRIGGER, TriggerSource.PHONE.name)
            .putExtra(RecorderService.EXTRA_ORIGIN, "quick settings tile")
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}
