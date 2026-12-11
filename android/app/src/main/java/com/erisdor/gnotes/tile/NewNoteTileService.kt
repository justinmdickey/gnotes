package com.erisdor.gnotes.tile

import android.content.Context
import android.content.Intent
import android.os.Build
import android.app.PendingIntent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.erisdor.gnotes.MainActivity
import com.erisdor.gnotes.data.LaunchActions

/** Quick Settings tile: same intent as the launcher shortcut, so MainActivity handles it identically. */
class NewNoteTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let {
            it.state = Tile.STATE_INACTIVE
            it.label = "New note"
            it.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // startActivityAndCollapse asks SystemUI to launch, and SystemUI itself shows the unlock prompt on a locked phone and
        // launches after it. Wrapping it in unlockAndRun made SystemUI ask twice and the second request was dropped: the PIN
        // was accepted but the note never opened (checked on an API 37 emulator).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // The Intent overload throws on API 34+; only the PendingIntent overload is allowed.
            startActivityAndCollapse(newNotePendingIntent(this))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(newNoteIntent(this))
        }
    }
}

/** The same intent Shortcuts uses for the launcher shortcut, plus NEW_TASK since a service starts it. */
fun newNoteIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(LaunchActions.NEW_NOTE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

fun newNotePendingIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context,
        0,
        newNoteIntent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )