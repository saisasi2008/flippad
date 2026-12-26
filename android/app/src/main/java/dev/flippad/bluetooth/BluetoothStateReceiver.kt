package dev.flippad.bluetooth

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build

/**
 * Listens for Android Bluetooth radio toggle events (`ACTION_STATE_CHANGED`)
 * so FlipPad automatically recovers HID SDP registration when Bluetooth turns back on.
 */
class BluetoothStateReceiver(
    private val onStateChanged: (enabled: Boolean) -> Unit,
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
        val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
        when (state) {
            BluetoothAdapter.STATE_ON -> onStateChanged(true)
            BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> onStateChanged(false)
        }
    }

    fun unregister(context: Context) {
        runCatching { context.unregisterReceiver(this) }
    }

    companion object {
        fun register(context: Context, onStateChanged: (enabled: Boolean) -> Unit): BluetoothStateReceiver {
            val receiver = BluetoothStateReceiver(onStateChanged)
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            return receiver
        }
    }
}
