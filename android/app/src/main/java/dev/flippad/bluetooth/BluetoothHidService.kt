package dev.flippad.bluetooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground keep-alive service for active Bluetooth HID sessions.
 * Safe across Android 9–15 (API 28–35).
 */
class BluetoothHidService : Service() {

    override fun onCreate() {
        super.onCreate()
        isRunning.set(true)
        ensureChannel()
    }

    override fun onDestroy() {
        isRunning.set(false)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val statusText = intent?.getStringExtra(EXTRA_STATUS) ?: DEFAULT_STATUS
                val notification = buildNotification(statusText)
                startForegroundSafely(notification)
                return START_NOT_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: SecurityException) {
            // Avoid ForegroundServiceDidNotStartInTimeException when startForeground fails after startForegroundService().
            isRunning.set(false)
            runCatching { stopForegroundCompat() }
            stopSelf()
        } catch (_: IllegalStateException) {
            isRunning.set(false)
            runCatching { stopForegroundCompat() }
            stopSelf()
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FlipPad Bluetooth HID",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the wireless controller connection active"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntentFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, pendingIntentFlags)
        }

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("FlipPad HID Active")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (contentIntent != null) {
                    setContentIntent(contentIntent)
                }
            }
            .build()
    }

    companion object {
        const val CHANNEL_ID = "flippad_hid"
        const val NOTIFICATION_ID = 4101
        const val ACTION_START = "dev.flippad.bluetooth.ACTION_START"
        const val ACTION_STOP = "dev.flippad.bluetooth.ACTION_STOP"
        const val EXTRA_STATUS = "extra_status"
        private const val DEFAULT_STATUS = "Bluetooth HID ready"
        private val isRunning = AtomicBoolean(false)

        fun start(context: Context, statusText: String = DEFAULT_STATUS) {
            // Check Bluetooth connect permission before calling startForegroundService() so Android 14+ doesn't crash.
            if (!BluetoothPermissions.hasConnectPermission(context)) return
            val intent = Intent(context, BluetoothHidService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS, statusText)
            }
            try {
                context.startForegroundService(intent)
            } catch (_: SecurityException) {
                // Ignore if runtime permissions are not yet granted.
            } catch (_: IllegalStateException) {
                // Ignore background launch restrictions.
            }
        }

        fun updateStatus(context: Context, statusText: String) {
            // Never resurrect a stopped foreground service from background callbacks.
            if (!isRunning.get()) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) return
            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val contentIntent = launchIntent?.let {
                PendingIntent.getActivity(
                    context,
                    0,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setContentTitle("FlipPad HID Active")
                .setContentText(statusText)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .apply { if (contentIntent != null) setContentIntent(contentIntent) }
                .build()
            runCatching { manager.notify(NOTIFICATION_ID, notification) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BluetoothHidService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.stopService(intent)
            } catch (_: IllegalStateException) {
                // Service already stopped.
            }
        }
    }
}
