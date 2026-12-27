package dev.flippad.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Deletes the temporary downloaded APK from `cacheDir/updates/` immediately after Android
 * completes an in-place app upgrade — even before the user reopens FlipPad.
 */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        UpdateManager.cleanupCachedUpdates(context)
    }
}
