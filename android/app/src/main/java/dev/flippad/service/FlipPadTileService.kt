package dev.flippad.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.flippad.FlipPadApp
import dev.flippad.MainActivity
import dev.flippad.R
import dev.flippad.domain.LinkState

/**
 * Android Quick Settings Tile ("FlipPad Remote") for 1-tap launch/reconnect
 * directly from the notification shade on Android 9–15.
 */
class FlipPadTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val linkStatus = (application as? FlipPadApp)?.hub?.status?.value
        qsTile?.apply {
            label = getString(R.string.tile_short_label)
            state = when (linkStatus?.state) {
                LinkState.CONNECTED -> Tile.STATE_ACTIVE
                LinkState.CONNECTING -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = when (linkStatus?.state) {
                    LinkState.CONNECTED -> linkStatus.label.ifBlank { getString(R.string.tile_subtitle_connected) }
                    LinkState.CONNECTING -> getString(R.string.tile_subtitle_connecting)
                    else -> getString(R.string.tile_subtitle_idle)
                }
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { launchMainActivity() }
        } else {
            launchMainActivity()
        }
    }

    private fun launchMainActivity() {
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                4201,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            launchLegacy(launch)
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun launchLegacy(launch: Intent) {
        startActivityAndCollapse(launch)
    }
}
