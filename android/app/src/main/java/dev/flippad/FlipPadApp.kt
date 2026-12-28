package dev.flippad

import android.app.Application
import dev.flippad.audio.KeySoundSynth
import dev.flippad.bluetooth.BluetoothHidManager
import dev.flippad.data.FlipPadPrefs
import dev.flippad.sensors.MotionEngine
import dev.flippad.transport.ConnectionHub
import dev.flippad.updater.UpdateManager

class FlipPadApp : Application() {
    lateinit var prefs: FlipPadPrefs
        private set

    lateinit var bluetooth: BluetoothHidManager
        private set

    lateinit var hub: ConnectionHub
        private set

    lateinit var motionEngine: MotionEngine
        private set

    lateinit var keySound: KeySoundSynth
        private set

    override fun onCreate() {
        super.onCreate()
        UpdateManager.cleanupCachedUpdates(this)
        prefs = FlipPadPrefs(this)
        bluetooth = BluetoothHidManager(this)
        hub = ConnectionHub(this, bluetooth, prefs)
        motionEngine = MotionEngine(this)
        keySound = KeySoundSynth(prefs.currentSettings().soundProfile)
    }

    // Note: Application.onTerminate() is only invoked on emulators, never on production devices.
    // Active component cleanup occurs in Activity/ViewModel/Service lifecycle callbacks.
    override fun onTerminate() {
        motionEngine.release()
        keySound.release()
        hub.release()
        bluetooth.shutdown()
        super.onTerminate()
    }
}
