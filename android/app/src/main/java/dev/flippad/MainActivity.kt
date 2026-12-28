package dev.flippad

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flippad.bluetooth.BluetoothStateReceiver
import dev.flippad.domain.TransportMode
import dev.flippad.transport.ConnectUriParser
import dev.flippad.ui.FlipPadRoot
import dev.flippad.ui.FlipPadViewModel
import dev.flippad.ui.components.FlipPadTab
import dev.flippad.ui.theme.FlipPadTheme

class MainActivity : ComponentActivity() {

    private val viewModel: FlipPadViewModel by viewModels {
        val app = application as FlipPadApp
        FlipPadViewModel.Factory(
            hub = app.hub,
            bluetooth = app.bluetooth,
            prefs = app.prefs,
            motionEngine = app.motionEngine,
            keySound = app.keySound,
        )
    }

    private var btStateReceiver: BluetoothStateReceiver? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshBluetoothState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        requestInitialRuntimePermissionsIfNeeded()
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }

        btStateReceiver = BluetoothStateReceiver.register(this) { enabled ->
            viewModel.refreshBluetoothState()
            if (enabled && viewModel.activeMode.value == TransportMode.BLUETOOTH_HID) {
                viewModel.registerBt()
            }
        }

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val landscapeLocked by viewModel.landscapeLocked.collectAsStateWithLifecycle()

            LaunchedEffect(settings.keepScreenOn) {
                if (settings.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(settings.oledDimMode) {
                val attrs = window.attributes
                attrs.screenBrightness = if (settings.oledDimMode) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attrs
            }

            LaunchedEffect(landscapeLocked) {
                requestedOrientation = if (landscapeLocked) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                if (landscapeLocked) {
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            FlipPadTheme {
                FlipPadRoot(
                    viewModel = viewModel,
                    onRequestBtPermission = ::requestBluetoothPermissions,
                    onMakeBtDiscoverable = ::requestBluetoothDiscoverable,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshBluetoothState()
        viewModel.onAppForegroundChanged(true)
    }

    override fun onPause() {
        viewModel.onAppForegroundChanged(false)
        super.onPause()
    }

    override fun onDestroy() {
        btStateReceiver?.unregister(this)
        btStateReceiver = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Hardware Volume Up / Down act as Next / Prev Slide on the DECK tab (eyes-free Presenter!)
        if (viewModel.selectedTab.value == FlipPadTab.DECK) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event?.repeatCount == 0) viewModel.sendQuickChip("{Right}")
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event?.repeatCount == 0) viewModel.sendQuickChip("{Left}")
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (viewModel.selectedTab.value == FlipPadTab.DECK &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        when (incoming.action) {
            Intent.ACTION_VIEW -> {
                val dataStr = incoming.dataString ?: return
                val parsed = ConnectUriParser.parse(dataStr) ?: return
                viewModel.requestQrConnect(parsed)
            }
            Intent.ACTION_SEND -> {
                if (incoming.type == "text/plain") {
                    val shared = incoming.getStringExtra(Intent.EXTRA_TEXT).orEmpty().take(4_000).trim()
                    if (shared.isNotEmpty()) {
                        viewModel.requestSharedText(shared)
                    }
                }
            }
            android.hardware.usb.UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                val accessory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    incoming.getParcelableExtra(
                        android.hardware.usb.UsbManager.EXTRA_ACCESSORY,
                        android.hardware.usb.UsbAccessory::class.java,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    incoming.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_ACCESSORY)
                }
                viewModel.handleUsbAccessoryAttached(accessory)
            }
        }
    }

    private fun requestInitialRuntimePermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permPrefs = getSharedPreferences("flippad_runtime_flags", MODE_PRIVATE)
            if (permPrefs.getBoolean("notif_perm_requested", false)) return
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permPrefs.edit().putBoolean("notif_perm_requested", true).apply()
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
    }

    private fun requestBluetoothPermissions() {
        val btPerms = viewModel.bluetooth.requiredRuntimePermissions()
        if (btPerms.isNotEmpty()) {
            permissionLauncher.launch(btPerms)
        } else {
            viewModel.refreshBluetoothState()
            viewModel.showMessage(getString(R.string.bt_perms_granted_legacy))
        }
    }

    private fun requestBluetoothDiscoverable() {
        try {
            viewModel.bluetooth.registerApp(forceReregister = false)
            startActivity(viewModel.bluetooth.buildDiscoverableIntent(120))
        } catch (se: SecurityException) {
            requestBluetoothPermissions()
        } catch (t: Throwable) {
            viewModel.showMessage(getString(R.string.bt_discoverable_error, t.message ?: getString(R.string.unavailable)))
        }
    }
}
