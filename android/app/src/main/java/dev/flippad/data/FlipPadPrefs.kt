package dev.flippad.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.flippad.audio.SwitchSoundProfile
import dev.flippad.domain.ChordScheduler
import dev.flippad.domain.DefaultMacroPresets
import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.MacroPreset
import dev.flippad.domain.TargetOs
import dev.flippad.sensors.GyroFilterMode
import dev.flippad.sensors.GyroSpace
import dev.flippad.sensors.SteeringCurveType
import dev.flippad.sensors.SteeringPlaneMode
import dev.flippad.sensors.TiltFilterMode
import dev.flippad.transport.DiscoveredHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class GamepadGlyphStyle(val label: String) {
    XBOX("Xbox"),
    PLAYSTATION("PlayStation"),
    SWITCH("Switch"),
}

enum class GamepadLayoutPreset(val label: String) {
    STANDARD("Standard"),
    STEAM("Steam"),
    RACING("Racing"),
    FPS("FPS"),
    MINIMAL("Minimal"),
    CUSTOM("Custom"),
}

enum class UpdateMode(val label: String) {
    AUTO_INSTALL("Auto install"),
    NOTIFY_ONLY("Notify only"),
    MANUAL("Manual"),
}

enum class GamepadGyroMode(val label: String) {
    OFF("Off"),
    AIR_MOUSE("Air-Mouse"),
    RIGHT_STICK("Right Stick"),
    TILT_STEER("Tilt Steer"),
}

enum class GyroActivationMode(val label: String) {
    TOGGLE("Toggle"),
    HOLD_L2("Hold L2"),
    HOLD_R2("Hold R2"),
    HOLD_L2_OR_R2("Hold L2/R2"),
}

/** Seven research-grounded racing gyro presets from `docs/gyro-racing-research.md` §6. */
enum class RacingGyroPreset(val label: String) {
    SIM("Sim"),
    GT_FORZA("GT/Forza"),
    F1("F1"),
    ARCADE_KART("Arcade"),
    DRIFT("Drift"),
    TRUCK("Truck ±90°"),
    BED_FLAT("Bed/Flat"),
    CUSTOM("Custom"),
}

/** Applies exact tuning constants for [preset] without changing unrelated user settings. */
fun applyRacingGyroPreset(base: FlipPadSettings, preset: RacingGyroPreset): FlipPadSettings =
    when (preset) {
        RacingGyroPreset.SIM -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 3.5f,
            tiltAnchorTauGSec = 1.5f,
            tiltMaxAngleDeg = 48f,
            tiltDeadzoneDeg = 0.4f,
            tiltCurveType = SteeringCurveType.S_CURVE,
            tiltExponent = 1.35f,
            tiltSCurveMix = 0.20f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 1.6f,
            tiltBeta = 0.10f,
            tiltMaxCutoffHz = 35.0f,
            tiltTremorGateDps = 2.0f,
            tiltRtcBoost = 1.8f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.5f,
            tiltLeadCompMs = 6.0f,
        )
        RacingGyroPreset.GT_FORZA -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 3.0f,
            tiltAnchorTauGSec = 1.2f,
            tiltMaxAngleDeg = 42f,
            tiltDeadzoneDeg = 0.6f,
            tiltCurveType = SteeringCurveType.POWER,
            tiltExponent = 1.25f,
            tiltSCurveMix = 0.0f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 1.8f,
            tiltBeta = 0.12f,
            tiltMaxCutoffHz = 38.0f,
            tiltTremorGateDps = 2.0f,
            tiltRtcBoost = 1.8f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.5f,
            tiltLeadCompMs = 6.0f,
        )
        RacingGyroPreset.F1 -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 3.0f,
            tiltAnchorTauGSec = 1.2f,
            tiltMaxAngleDeg = 34f,
            tiltDeadzoneDeg = 0.3f,
            tiltCurveType = SteeringCurveType.POWER,
            tiltExponent = 1.05f,
            tiltSCurveMix = 0.0f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 2.2f,
            tiltBeta = 0.18f,
            tiltMaxCutoffHz = 45.0f,
            tiltTremorGateDps = 1.5f,
            tiltRtcBoost = 2.0f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 30.0f,
            tiltNotchQ = 2.0f,
            tiltLeadCompMs = 8.0f,
        )
        RacingGyroPreset.ARCADE_KART -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 2.0f,
            tiltAnchorTauGSec = 0.8f,
            tiltMaxAngleDeg = 36f,
            tiltDeadzoneDeg = 1.5f,
            tiltCurveType = SteeringCurveType.POWER,
            tiltExponent = 1.15f,
            tiltSCurveMix = 0.0f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 1.5f,
            tiltBeta = 0.09f,
            tiltMaxCutoffHz = 28.0f,
            tiltTremorGateDps = 3.0f,
            tiltRtcBoost = 1.5f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.0f,
            tiltLeadCompMs = 4.0f,
        )
        RacingGyroPreset.DRIFT -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 3.5f,
            tiltAnchorTauGSec = 1.5f,
            tiltMaxAngleDeg = 55f,
            tiltDeadzoneDeg = 0.5f,
            tiltCurveType = SteeringCurveType.POWER,
            tiltExponent = 1.15f,
            tiltSCurveMix = 0.0f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 2.0f,
            tiltBeta = 0.16f,
            tiltMaxCutoffHz = 45.0f,
            tiltTremorGateDps = 2.0f,
            tiltRtcBoost = 2.5f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.5f,
            tiltLeadCompMs = 8.0f,
        )
        RacingGyroPreset.TRUCK -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.GRAVITY_HYBRID,
            tiltVqfTauAccSec = 3.0f,
            tiltAnchorTauGSec = 1.5f,
            tiltMaxAngleDeg = 90f,
            tiltDeadzoneDeg = 0.8f,
            tiltCurveType = SteeringCurveType.S_CURVE,
            tiltExponent = 1.55f,
            tiltSCurveMix = 0.30f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 1.2f,
            tiltBeta = 0.06f,
            tiltMaxCutoffHz = 24.0f,
            tiltTremorGateDps = 2.5f,
            tiltRtcBoost = 1.4f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.5f,
            tiltLeadCompMs = 0.0f,
        )
        RacingGyroPreset.BED_FLAT -> base.copy(
            racingGyroPreset = preset,
            tiltSteeringPlane = SteeringPlaneMode.FREE_AXIS_3D,
            tiltVqfTauAccSec = 3.0f,
            tiltAnchorTauGSec = 1.5f,
            tiltMaxAngleDeg = 40f,
            tiltDeadzoneDeg = 0.8f,
            tiltCurveType = SteeringCurveType.POWER,
            tiltExponent = 1.25f,
            tiltSCurveMix = 0.0f,
            tiltAntiDeadzone = 0.0f,
            tiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
            tiltMinCutoffHz = 1.6f,
            tiltBeta = 0.10f,
            tiltMaxCutoffHz = 32.0f,
            tiltTremorGateDps = 2.0f,
            tiltRtcBoost = 1.8f,
            tiltNotchEnabled = true,
            tiltNotchFreqHz = 25.0f,
            tiltNotchQ = 2.5f,
            tiltLeadCompMs = 4.0f,
        )
        RacingGyroPreset.CUSTOM -> base.copy(racingGyroPreset = preset)
    }

data class FlipPadSettings(
    val targetOs: TargetOs = TargetOs.WINDOWS,
    val descriptorProfile: HidDescriptorProfile = HidDescriptorProfile.COMBO_ALL,
    val pointerSensitivity: Float = 1.4f,
    val scrollSensitivity: Float = 1.0f,
    val gyroSensitivity: Float = 1.2f,
    val gyroDeadzone: Float = 1.5f,
    val gyroAccel: Float = 1.0f,
    val gyroInvertX: Boolean = false,
    val gyroInvertY: Boolean = false,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f,
    val gyroSpace: GyroSpace = GyroSpace.PLAYER,
    val gyroFilterMode: GyroFilterMode = GyroFilterMode.ISOTROPIC_ADAPTIVE,
    val gyroVerticalScale: Float = 0.89f,
    val gyroSmoothThresholdDps: Float = 4.0f,
    val gyroLeadCompMs: Float = 0f,
    val gyroTriggerDampening: Float = 0.35f,
    val gyroClickFreeze: Boolean = true,
    val gamepadGyroMode: GamepadGyroMode = GamepadGyroMode.AIR_MOUSE,
    val priorNonRacingGyroMode: GamepadGyroMode = GamepadGyroMode.AIR_MOUSE,
    val gyroActivationMode: GyroActivationMode = GyroActivationMode.TOGGLE,
    val gyroAutoSleepFlat: Boolean = false,
    val dsuStreamEnabled: Boolean = false,
    val racingGyroPreset: RacingGyroPreset = RacingGyroPreset.GT_FORZA,
    val tiltMaxAngleDeg: Float = 42f,
    val tiltDeadzoneDeg: Float = 0.6f,
    val tiltAntiDeadzone: Float = 0.0f,
    val tiltExponent: Float = 1.25f,
    val tiltCurveType: SteeringCurveType = SteeringCurveType.POWER,
    val tiltSCurveMix: Float = 0.0f,
    val tiltInvertSteer: Boolean = false,
    val tiltSteeringPlane: SteeringPlaneMode = SteeringPlaneMode.GRAVITY_HYBRID,
    val tiltFilterMode: TiltFilterMode = TiltFilterMode.GYRO_ONE_EURO,
    val tiltMinCutoffHz: Float = 1.8f,
    val tiltBeta: Float = 0.12f,
    val tiltMaxCutoffHz: Float = 38.0f,
    val tiltTremorGateDps: Float = 2.0f,
    val tiltRtcBoost: Float = 1.8f,
    val tiltAnchorTauGSec: Float = 1.2f,
    val tiltVqfTauAccSec: Float = 3.0f,
    val tiltNotchEnabled: Boolean = true,
    val tiltNotchFreqHz: Float = 25.0f,
    val tiltNotchQ: Float = 2.5f,
    val tiltLeadCompMs: Float = 6.0f,
    val tiltConfigVersion: Int = CURRENT_TILT_CONFIG_VERSION,
    val switchSwapFaceButtons: Boolean = false,
    val chordIntervalMs: Long = ChordScheduler.DEFAULT_INTERVAL_MS,
    val hapticsEnabled: Boolean = true,
    val soundProfile: SwitchSoundProfile = SwitchSoundProfile.TACTILE_BROWN,
    val gamepadGlyphStyle: GamepadGlyphStyle = GamepadGlyphStyle.XBOX,
    val gamepadLayoutPreset: GamepadLayoutPreset = GamepadLayoutPreset.STEAM,
    val keepScreenOn: Boolean = true,
    val oledDimMode: Boolean = false,
    val savedWifiHost: String = "",
    val savedTailscaleIp: String = "",
    val savedPin: String = "",
    val savedWolMac: String = "",
    val wifiPort: Int = DiscoveredHost.DEFAULT_WIRE_PORT,
    val usbPort: Int = DiscoveredHost.DEFAULT_WIRE_PORT,
    val imeQuickBarKeys: List<String> = DEFAULT_IME_QUICK_BAR_KEYS,
    val updateMode: UpdateMode = UpdateMode.NOTIFY_ONLY,
    val lastUpdateCheckMs: Long = 0L,
) {
    companion object {
        const val CURRENT_TILT_CONFIG_VERSION = 2
        val DEFAULT_IME_QUICK_BAR_KEYS: List<String> = listOf(
            "Esc", "Tab", "Ctrl", "Alt", "Win",
            "Left", "Down", "Up", "Right",
            "Ctrl+C", "Ctrl+V", "Ctrl+Z", "Alt+Tab", "Win+D",
            "F1", "F2", "F3", "F4", "F5", "F6",
            "F7", "F8", "F9", "F10", "F11", "F12",
        )
    }
}

/**
 * SharedPreferences-backed JSON store for [FlipPadSettings] and custom [MacroPreset]s.
 * Every read falls back safely to defaults on missing keys, schema additions, or corrupted JSON.
 */
class FlipPadPrefs internal constructor(
    context: Context,
    private val secretBox: SecretBox = KeystoreSecretBox,
) {

    constructor(context: Context) : this(context, KeystoreSecretBox)

    private val prefsLock = Any()
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<FlipPadSettings> = _settings.asStateFlow()

    private val _macros = MutableStateFlow(loadMacros())
    val macros: StateFlow<List<MacroPreset>> = _macros.asStateFlow()

    private val _customLayouts = MutableStateFlow(loadCustomLayouts())
    val customLayouts: StateFlow<List<GamepadLayoutConfig>> = _customLayouts.asStateFlow()

    private val _activeLayouts = MutableStateFlow(loadActiveLayouts())
    val activeLayouts: StateFlow<Map<String, GamepadLayoutConfig>> = _activeLayouts.asStateFlow()

    private val _hostProfiles = MutableStateFlow(loadHostProfiles())
    val hostProfiles: StateFlow<List<HostProfile>> = _hostProfiles.asStateFlow()

    val deviceId: String by lazy {
        prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            ?: "android-${java.util.UUID.randomUUID().toString().replace("-", "").take(16)}".also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }
    }

    fun currentSettings(): FlipPadSettings = _settings.value

    fun saveSettings(newSettings: FlipPadSettings) = synchronized(prefsLock) {
        val sanitized = sanitize(newSettings)
        val encoded = encodeSettings(sanitized, _settings.value) ?: return@synchronized
        prefs.edit().putString(KEY_SETTINGS, encoded.toString()).apply()
        _settings.value = sanitized
    }

    fun updateSettings(transform: (FlipPadSettings) -> FlipPadSettings) = synchronized(prefsLock) {
        saveSettings(transform(_settings.value))
    }

    fun currentMacros(): List<MacroPreset> = _macros.value

    fun saveMacros(list: List<MacroPreset>) = synchronized(prefsLock) {
        val capped = list.take(MAX_MACROS)
        prefs.edit().putString(KEY_MACROS, encodeMacros(capped).toString()).apply()
        _macros.value = capped
    }

    fun upsertMacro(preset: MacroPreset) = synchronized(prefsLock) {
        val current = _macros.value.toMutableList()
        val idx = current.indexOfFirst { it.id == preset.id }
        if (idx >= 0) {
            current[idx] = preset
        } else {
            current.add(preset)
        }
        saveMacros(current)
    }

    fun deleteMacro(id: String) = synchronized(prefsLock) {
        saveMacros(_macros.value.filterNot { it.id == id })
    }

    fun resetMacrosToDefault() = synchronized(prefsLock) {
        saveMacros(emptyList())
    }

    /**
     * Returns built-in presets merged with user custom macros.
     */
    fun allMacros(): List<MacroPreset> = DefaultMacroPresets + _macros.value

    fun getActiveLayout(preset: GamepadLayoutPreset, landscape: Boolean): GamepadLayoutConfig {
        val key = layoutKey(preset, landscape)
        val fallback = GamepadLayoutPresets.defaultFor(preset, landscape)
        val saved = _activeLayouts.value[key] ?: return fallback
        return saved.withMissingControls(fallback)
    }

    fun saveActiveLayout(preset: GamepadLayoutPreset, config: GamepadLayoutConfig) = synchronized(prefsLock) {
        val key = layoutKey(preset, config.isLandscape)
        val clean = config.sanitized()
        val updated = _activeLayouts.value.toMutableMap()
        updated[key] = clean
        prefs.edit().putString(KEY_ACTIVE_LAYOUTS, encodeLayoutMap(updated).toString()).apply()
        _activeLayouts.value = updated
    }

    fun resetLayout(preset: GamepadLayoutPreset, landscape: Boolean): GamepadLayoutConfig = synchronized(prefsLock) {
        val key = layoutKey(preset, landscape)
        val updated = _activeLayouts.value.toMutableMap()
        updated.remove(key)
        prefs.edit().putString(KEY_ACTIVE_LAYOUTS, encodeLayoutMap(updated).toString()).apply()
        _activeLayouts.value = updated
        GamepadLayoutPresets.defaultFor(preset, landscape)
    }

    fun getCustomLayouts(): List<GamepadLayoutConfig> = _customLayouts.value

    fun saveCustomLayout(config: GamepadLayoutConfig) = synchronized(prefsLock) {
        val clean = config.sanitized()
        val current = _customLayouts.value.toMutableList()
        val idx = current.indexOfFirst { it.id == clean.id }
        if (idx >= 0) {
            current[idx] = clean
        } else if (current.size < MAX_CUSTOM_LAYOUTS) {
            current.add(clean)
        } else {
            return@synchronized
        }
        prefs.edit().putString(KEY_CUSTOM_LAYOUTS, encodeLayoutList(current).toString()).apply()
        _customLayouts.value = current
    }

    fun deleteCustomLayout(id: String) = synchronized(prefsLock) {
        val filtered = _customLayouts.value.filterNot { it.id == id }
        prefs.edit().putString(KEY_CUSTOM_LAYOUTS, encodeLayoutList(filtered).toString()).apply()
        _customLayouts.value = filtered
    }

    fun currentHostProfiles(): List<HostProfile> = _hostProfiles.value

    fun upsertHostProfile(profile: HostProfile, allowFingerprintOverride: Boolean = false) = synchronized(prefsLock) {
        if (profile.id.isBlank()) return@synchronized
        val current = _hostProfiles.value.toMutableList()
        val idx = current.indexOfFirst { existing -> existing.id == profile.id }
            .takeIf { it >= 0 }
            ?: current.indexOfFirst { existing ->
                profile.tofuFingerprint.isNotBlank() &&
                    existing.tofuFingerprint.equals(profile.tofuFingerprint, ignoreCase = true)
            }.takeIf { it >= 0 }
            ?: current.indexOfFirst { existing ->
                val isLegacyIpKeyed = existing.id.isBlank() ||
                    existing.id == existing.lanIp ||
                    existing.id == existing.tailscaleIp
                isLegacyIpKeyed && (
                    (profile.lanIp.isNotBlank() && existing.lanIp == profile.lanIp) ||
                        (profile.tailscaleIp.isNotBlank() && existing.tailscaleIp == profile.tailscaleIp)
                    )
            }
        if (idx >= 0) {
            val prev = current[idx]
            val fpChanged = profile.tofuFingerprint.isNotBlank() &&
                prev.tofuFingerprint.isNotBlank() &&
                !profile.tofuFingerprint.equals(prev.tofuFingerprint, ignoreCase = true)
            // Never allow a mismatched-fingerprint update to hijack endpoints or overwrite pinned keys.
            if (fpChanged && !allowFingerprintOverride) {
                return@synchronized
            }
            val resolvedFp = when {
                prev.tofuFingerprint.isBlank() -> profile.tofuFingerprint
                allowFingerprintOverride && profile.tofuFingerprint.isNotBlank() -> profile.tofuFingerprint
                else -> prev.tofuFingerprint
            }
            val resolvedToken = when {
                fpChanged && allowFingerprintOverride -> profile.authToken
                else -> profile.authToken.ifBlank { prev.authToken }
            }
            current[idx] = prev.copy(
                id = prev.id.ifBlank { profile.id },
                name = profile.name.take(MAX_PROFILE_NAME_LEN).ifBlank { prev.name },
                targetOs = profile.targetOs,
                btAddress = profile.btAddress.ifBlank { prev.btAddress },
                btDescriptorProfile = profile.btDescriptorProfile,
                lanIp = profile.lanIp.ifBlank { prev.lanIp },
                tailscaleIp = profile.tailscaleIp.ifBlank { prev.tailscaleIp },
                port = profile.port.coerceIn(1, 65535),
                wolMac = profile.wolMac.ifBlank { prev.wolMac },
                tofuFingerprint = resolvedFp,
                authToken = resolvedToken,
            )
        } else {
            if (current.size >= MAX_HOST_PROFILES) {
                current.removeAt(current.lastIndex)
            }
            current.add(0, profile.copy(name = profile.name.take(MAX_PROFILE_NAME_LEN)))
        }
        val existingTokensById = _hostProfiles.value.associate { it.id to it.authToken }
        val rawPrevList = prefs.getString(KEY_HOST_PROFILES, null)?.let { HostProfile.decodeList(it) }.orEmpty()
        val prevStoredTokensById = rawPrevList.associate { it.id to it.authToken }
        val encryptedForDisk = current.map { p ->
            val enc = encryptTokenPreserving(p.authToken, existingTokensById[p.id], prevStoredTokensById[p.id])
                ?: return@synchronized
            p.copy(authToken = enc)
        }
        prefs.edit().putString(KEY_HOST_PROFILES, HostProfile.encodeList(encryptedForDisk)).apply()
        _hostProfiles.value = current
    }

    fun clearHostAuthToken(hostId: String? = null, ip: String? = null) = synchronized(prefsLock) {
        val current = _hostProfiles.value.toMutableList()
        val idx = (if (!hostId.isNullOrBlank()) {
            current.indexOfFirst { it.id.equals(hostId, ignoreCase = true) }
        } else {
            -1
        }).takeIf { it >= 0 } ?: run {
            val cleanIp = ip?.trim().orEmpty()
            if (cleanIp.isNotEmpty()) {
                current.indexOfFirst { it.lanIp == cleanIp || it.tailscaleIp == cleanIp }
            } else {
                -1
            }
        }
        if (idx < 0 || current[idx].authToken.isEmpty()) return@synchronized
        current[idx] = current[idx].copy(authToken = "")
        val prevStoredTokensById = prefs.getString(KEY_HOST_PROFILES, null)
            ?.let { HostProfile.decodeList(it) }.orEmpty().associate { it.id to it.authToken }
        val encryptedForDisk = current.map { p ->
            val enc = if (p.authToken.isEmpty()) "" else encryptTokenPreserving(p.authToken, p.authToken, prevStoredTokensById[p.id])
                ?: return@synchronized
            p.copy(authToken = enc)
        }
        prefs.edit().putString(KEY_HOST_PROFILES, HostProfile.encodeList(encryptedForDisk)).apply()
        _hostProfiles.value = current
    }

    fun deleteHostProfile(id: String) = synchronized(prefsLock) {
        val filtered = _hostProfiles.value.filterNot { it.id == id }
        val prevStoredTokensById = prefs.getString(KEY_HOST_PROFILES, null)
            ?.let { HostProfile.decodeList(it) }.orEmpty().associate { it.id to it.authToken }
        val encryptedForDisk = filtered.map { p ->
            val enc = encryptTokenPreserving(p.authToken, p.authToken, prevStoredTokensById[p.id])
                ?: return@synchronized
            p.copy(authToken = enc)
        }
        prefs.edit().putString(KEY_HOST_PROFILES, HostProfile.encodeList(encryptedForDisk)).apply()
        _hostProfiles.value = filtered
    }

    fun findHostProfile(hostId: String? = null, ip: String? = null): HostProfile? {
        val profiles = _hostProfiles.value
        if (!hostId.isNullOrBlank()) {
            profiles.firstOrNull { it.id.equals(hostId, ignoreCase = true) }?.let { return it }
        }
        val cleanIp = ip?.trim().orEmpty()
        if (cleanIp.isNotEmpty()) {
            profiles.firstOrNull { it.lanIp == cleanIp || it.tailscaleIp == cleanIp }?.let { return it }
        }
        return null
    }

    fun exportAllJson(): String {
        val root = JSONObject()
        root.put("schema", EXPORT_SCHEMA_VERSION)
        root.put("app", "FlipPad")
        // Redact live credentials (PIN & per-host authTokens) from exported backups
        val safeSettings = _settings.value.copy(savedPin = "", oledDimMode = false)
        val safeProfiles = _hostProfiles.value.map { it.copy(authToken = "") }
        root.put("settings", encodeSettings(safeSettings) ?: JSONObject())
        root.put("macros", encodeMacros(_macros.value))
        root.put("activeLayouts", encodeLayoutMap(_activeLayouts.value))
        root.put("customLayouts", encodeLayoutList(_customLayouts.value))
        root.put("hostProfiles", JSONArray(HostProfile.encodeList(safeProfiles)))
        return root.toString(2)
    }

    fun importAllJson(raw: String, allowSecurityOverwrite: Boolean = false): Result<Unit> = runCatching {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_IMPORT_BYTES) {
            "Backup JSON exceeds ${MAX_IMPORT_BYTES / 1024} KiB limit"
        }
        synchronized(prefsLock) {
            val root = JSONObject(raw)
            val recognizedKeys = setOf("settings", "macros", "activeLayouts", "customLayouts", "hostProfiles")
            val hasRecognized = recognizedKeys.any { root.has(it) && !root.isNull(it) }
            require(hasRecognized) { "Backup JSON contains no recognized FlipPad sections" }

            // Stage & validate every section before writing any preference (atomic commit).
            var nextSettings: FlipPadSettings? = null
            var nextSettingsJson: String? = null
            if (root.has("settings") && !root.isNull("settings")) {
                val imported = decodeSettings(root.getJSONObject("settings")).copy(oledDimMode = false)
                val mergedPin = if (allowSecurityOverwrite && imported.savedPin.isNotBlank()) {
                    imported.savedPin
                } else {
                    _settings.value.savedPin
                }
                val merged = sanitize(imported.copy(savedPin = mergedPin))
                nextSettingsJson = encodeSettings(merged, _settings.value)?.toString()
                    ?: error("KeyStore unavailable to store settings securely")
                nextSettings = merged
            }

            var nextMacros: List<MacroPreset>? = null
            if (root.has("macros") && !root.isNull("macros")) {
                nextMacros = decodeMacros(root.getJSONArray("macros")).take(MAX_MACROS)
            }

            var nextActiveLayouts: Map<String, GamepadLayoutConfig>? = null
            if (root.has("activeLayouts") && !root.isNull("activeLayouts")) {
                nextActiveLayouts = decodeLayoutMap(root.getJSONObject("activeLayouts"))
            }

            var nextCustomLayouts: List<GamepadLayoutConfig>? = null
            if (root.has("customLayouts") && !root.isNull("customLayouts")) {
                nextCustomLayouts = decodeLayoutList(root.getJSONArray("customLayouts")).take(MAX_CUSTOM_LAYOUTS)
            }

            var nextProfiles: List<HostProfile>? = null
            var nextProfilesJson: String? = null
            if (root.has("hostProfiles") && !root.isNull("hostProfiles")) {
                val existing = _hostProfiles.value
                val existingById = existing.associateBy { it.id }
                val prevStoredById = prefs.getString(KEY_HOST_PROFILES, null)
                    ?.let { HostProfile.decodeList(it) }.orEmpty().associate { it.id to it.authToken }
                val decodedRaw = HostProfile.decodeList(root.getJSONArray("hostProfiles").toString())
                    .take(MAX_HOST_PROFILES)
                val mergedProfiles = if (allowSecurityOverwrite) {
                    decodedRaw.map { p ->
                        val prev = existingById[p.id]
                        if (p.authToken.isBlank() && prev != null) p.copy(authToken = prev.authToken) else p
                    }
                } else {
                    // Preserve all existing pinned TOFU fingerprints & authTokens; only add new unpinned hosts
                    // or update non-security metadata when the fingerprint matches.
                    val out = existing.toMutableList()
                    for (p in decodedRaw) {
                        if (p.id.isBlank()) continue
                        val idx = out.indexOfFirst { it.id == p.id }
                        if (idx < 0) {
                            out.add(p.copy(authToken = "", tofuFingerprint = ""))
                        } else {
                            val prev = out[idx]
                            val fpConflict = p.tofuFingerprint.isNotBlank() &&
                                prev.tofuFingerprint.isNotBlank() &&
                                !p.tofuFingerprint.equals(prev.tofuFingerprint, ignoreCase = true)
                            if (!fpConflict) {
                                out[idx] = prev.copy(
                                    name = p.name.take(MAX_PROFILE_NAME_LEN).ifBlank { prev.name },
                                    targetOs = p.targetOs,
                                    btDescriptorProfile = p.btDescriptorProfile,
                                    wolMac = p.wolMac.ifBlank { prev.wolMac },
                                )
                            }
                        }
                    }
                    out.take(MAX_HOST_PROFILES)
                }
                val encryptedForDisk = mergedProfiles.map { p ->
                    val enc = encryptTokenPreserving(p.authToken, existingById[p.id]?.authToken, prevStoredById[p.id])
                        ?: error("KeyStore unavailable to store host credentials securely")
                    p.copy(authToken = enc)
                }
                nextProfilesJson = HostProfile.encodeList(encryptedForDisk)
                nextProfiles = mergedProfiles
            }

            val editor = prefs.edit()
            nextSettingsJson?.let { editor.putString(KEY_SETTINGS, it) }
            nextMacros?.let { editor.putString(KEY_MACROS, encodeMacros(it).toString()) }
            nextActiveLayouts?.let { editor.putString(KEY_ACTIVE_LAYOUTS, encodeLayoutMap(it).toString()) }
            nextCustomLayouts?.let { editor.putString(KEY_CUSTOM_LAYOUTS, encodeLayoutList(it).toString()) }
            nextProfilesJson?.let { editor.putString(KEY_HOST_PROFILES, it) }
            editor.apply()

            nextSettings?.let { _settings.value = it }
            nextMacros?.let { _macros.value = it }
            nextActiveLayouts?.let { _activeLayouts.value = it }
            nextCustomLayouts?.let { _customLayouts.value = it }
            nextProfiles?.let { _hostProfiles.value = it }
        }
    }

    private fun loadSettings(): FlipPadSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return FlipPadSettings()
        return try {
            decodeSettings(JSONObject(raw))
        } catch (_: Throwable) {
            FlipPadSettings()
        }
    }

    private fun loadMacros(): List<MacroPreset> {
        val raw = prefs.getString(KEY_MACROS, null) ?: return emptyList()
        return try {
            decodeMacros(JSONArray(raw))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun loadActiveLayouts(): Map<String, GamepadLayoutConfig> {
        val raw = prefs.getString(KEY_ACTIVE_LAYOUTS, null) ?: return emptyMap()
        return try {
            decodeLayoutMap(JSONObject(raw))
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun loadCustomLayouts(): List<GamepadLayoutConfig> {
        val raw = prefs.getString(KEY_CUSTOM_LAYOUTS, null) ?: return emptyList()
        return try {
            decodeLayoutList(JSONArray(raw))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun loadHostProfiles(): List<HostProfile> {
        val raw = prefs.getString(KEY_HOST_PROFILES, null) ?: return emptyList()
        return HostProfile.decodeList(raw).map { p ->
            val dec = secretBox.decryptOrNull(p.authToken)
            p.copy(authToken = dec ?: "")
        }
    }

    private fun encryptTokenPreserving(
        plain: String,
        existingPlain: String?,
        existingStoredCipher: String?,
    ): String? {
        if (plain.isEmpty()) return ""
        val encrypted = secretBox.encryptOrNull(plain)
        if (encrypted != null) return encrypted
        // Transient KeyStore error: keep prior ciphertext when secret didn't change rather than wiping it.
        if (plain == existingPlain && !existingStoredCipher.isNullOrEmpty()) return existingStoredCipher
        return null
    }

    private fun layoutKey(preset: GamepadLayoutPreset, landscape: Boolean): String =
        "${preset.name}_${if (landscape) "L" else "P"}"

    private fun encodeLayoutMap(map: Map<String, GamepadLayoutConfig>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v.toJson())
        return obj
    }

    private fun decodeLayoutMap(obj: JSONObject): Map<String, GamepadLayoutConfig> {
        val out = LinkedHashMap<String, GamepadLayoutConfig>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val child = obj.optJSONObject(k) ?: continue
            try {
                out[k] = GamepadLayoutConfig.fromJson(child)
            } catch (_: Throwable) {
                // Skip corrupted entry safely.
            }
        }
        return out
    }

    private fun encodeLayoutList(list: List<GamepadLayoutConfig>): JSONArray {
        val arr = JSONArray()
        for (item in list) arr.put(item.toJson())
        return arr
    }

    private fun decodeLayoutList(arr: JSONArray): List<GamepadLayoutConfig> = buildList {
        for (i in 0 until arr.length()) {
            val child = arr.optJSONObject(i) ?: continue
            try {
                add(GamepadLayoutConfig.fromJson(child))
            } catch (_: Throwable) {
                // Skip corrupted entry safely.
            }
        }
    }

    private fun sanitize(s: FlipPadSettings): FlipPadSettings = s.copy(
        pointerSensitivity = s.pointerSensitivity.takeIf { it.isFinite() }?.coerceIn(0.2f, 5.0f) ?: 1.4f,
        scrollSensitivity = s.scrollSensitivity.takeIf { it.isFinite() }?.coerceIn(0.2f, 5.0f) ?: 1.0f,
        gyroSensitivity = s.gyroSensitivity.takeIf { it.isFinite() }?.coerceIn(0.2f, 5.0f) ?: 1.2f,
        gyroDeadzone = s.gyroDeadzone.takeIf { it.isFinite() }?.coerceIn(0.0f, 10.0f) ?: 1.5f,
        gyroAccel = s.gyroAccel.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.0f) ?: 1.0f,
        gyroBiasX = s.gyroBiasX.takeIf { it.isFinite() }?.coerceIn(-30f, 30f) ?: 0f,
        gyroBiasY = s.gyroBiasY.takeIf { it.isFinite() }?.coerceIn(-30f, 30f) ?: 0f,
        gyroBiasZ = s.gyroBiasZ.takeIf { it.isFinite() }?.coerceIn(-30f, 30f) ?: 0f,
        gyroVerticalScale = s.gyroVerticalScale.takeIf { it.isFinite() }?.coerceIn(0.4f, 1.6f) ?: 0.89f,
        gyroSmoothThresholdDps = s.gyroSmoothThresholdDps.takeIf { it.isFinite() }?.coerceIn(0f, 40f) ?: 4.0f,
        gyroLeadCompMs = s.gyroLeadCompMs.takeIf { it.isFinite() }?.coerceIn(0f, 20f) ?: 0f,
        gyroTriggerDampening = s.gyroTriggerDampening.takeIf { it.isFinite() }?.coerceIn(0f, 0.9f) ?: 0.35f,
        tiltMaxAngleDeg = s.tiltMaxAngleDeg.takeIf { it.isFinite() }?.coerceIn(15.0f, 90.0f) ?: 42f,
        tiltDeadzoneDeg = s.tiltDeadzoneDeg.takeIf { it.isFinite() }?.coerceIn(0.0f, 15.0f) ?: 0.6f,
        tiltAntiDeadzone = s.tiltAntiDeadzone.takeIf { it.isFinite() }?.coerceIn(0.0f, 0.45f) ?: 0.0f,
        tiltExponent = s.tiltExponent.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.25f,
        tiltSCurveMix = s.tiltSCurveMix.takeIf { it.isFinite() }?.coerceIn(0.0f, 1.0f) ?: 0.0f,
        tiltMinCutoffHz = s.tiltMinCutoffHz.takeIf { it.isFinite() }?.coerceIn(0.5f, 10.0f) ?: 1.8f,
        tiltBeta = s.tiltBeta.takeIf { it.isFinite() }?.coerceIn(0.0f, 0.5f) ?: 0.12f,
        tiltMaxCutoffHz = s.tiltMaxCutoffHz.takeIf { it.isFinite() }?.coerceIn(8.0f, 60.0f) ?: 38.0f,
        tiltTremorGateDps = s.tiltTremorGateDps.takeIf { it.isFinite() }?.coerceIn(0.0f, 10.0f) ?: 2.0f,
        tiltRtcBoost = s.tiltRtcBoost.takeIf { it.isFinite() }?.coerceIn(1.0f, 3.5f) ?: 1.8f,
        tiltAnchorTauGSec = s.tiltAnchorTauGSec.takeIf { it.isFinite() }?.coerceIn(0.3f, 5.0f) ?: 1.2f,
        tiltVqfTauAccSec = s.tiltVqfTauAccSec.takeIf { it.isFinite() }?.coerceIn(1.0f, 8.0f) ?: 3.0f,
        tiltNotchFreqHz = s.tiltNotchFreqHz.takeIf { it.isFinite() }?.coerceIn(10.0f, 45.0f) ?: 25.0f,
        tiltNotchQ = s.tiltNotchQ.takeIf { it.isFinite() }?.coerceIn(0.5f, 8.0f) ?: 2.5f,
        tiltLeadCompMs = s.tiltLeadCompMs.takeIf { it.isFinite() }?.coerceIn(0.0f, 12.0f) ?: 6.0f,
        tiltConfigVersion = FlipPadSettings.CURRENT_TILT_CONFIG_VERSION,
        chordIntervalMs = ChordScheduler.clampInterval(s.chordIntervalMs),
        wifiPort = s.wifiPort.coerceIn(1, 65535),
        usbPort = s.usbPort.coerceIn(1, 65535),
        imeQuickBarKeys = s.imeQuickBarKeys.map { it.trim().take(32) }.filter { it.isNotEmpty() }.take(MAX_QUICK_BAR_KEYS).ifEmpty { FlipPadSettings.DEFAULT_IME_QUICK_BAR_KEYS },
        lastUpdateCheckMs = s.lastUpdateCheckMs.coerceAtLeast(0L),
    )

    private fun encodeSettings(s: FlipPadSettings, previous: FlipPadSettings? = null): JSONObject? {
        val prevStoredPin = runCatching {
            prefs.getString(KEY_SETTINGS, null)?.let { JSONObject(it).optString("savedPin", "") }
        }.getOrNull()
        val encodedPin = encryptTokenPreserving(s.savedPin, previous?.savedPin, prevStoredPin) ?: return null
        val obj = JSONObject()
        obj.put("targetOs", s.targetOs.name)
        obj.put("descriptorProfile", s.descriptorProfile.name)
        obj.put("pointerSensitivity", s.pointerSensitivity.toDouble())
        obj.put("scrollSensitivity", s.scrollSensitivity.toDouble())
        obj.put("gyroSensitivity", s.gyroSensitivity.toDouble())
        obj.put("gyroDeadzoneDegPerSec", s.gyroDeadzone.toDouble())
        obj.put("gyroAccel", s.gyroAccel.toDouble())
        obj.put("gyroInvertX", s.gyroInvertX)
        obj.put("gyroInvertY", s.gyroInvertY)
        obj.put("gyroBiasX", s.gyroBiasX.toDouble())
        obj.put("gyroBiasY", s.gyroBiasY.toDouble())
        obj.put("gyroBiasZ", s.gyroBiasZ.toDouble())
        obj.put("gyroSpace", s.gyroSpace.name)
        obj.put("gyroFilterMode", s.gyroFilterMode.name)
        obj.put("gyroVerticalScale", s.gyroVerticalScale.toDouble())
        obj.put("gyroSmoothThresholdDps", s.gyroSmoothThresholdDps.toDouble())
        obj.put("gyroLeadCompMs", s.gyroLeadCompMs.toDouble())
        obj.put("gyroTriggerDampening", s.gyroTriggerDampening.toDouble())
        obj.put("gyroClickFreeze", s.gyroClickFreeze)
        obj.put("gamepadGyroMode", s.gamepadGyroMode.name)
        obj.put("priorNonRacingGyroMode", s.priorNonRacingGyroMode.name)
        obj.put("gyroActivationMode", s.gyroActivationMode.name)
        obj.put("gyroAutoSleepFlat", s.gyroAutoSleepFlat)
        obj.put("dsuStreamEnabled", s.dsuStreamEnabled)
        obj.put("racingGyroPreset", s.racingGyroPreset.name)
        obj.put("tiltMaxAngleDeg", s.tiltMaxAngleDeg.toDouble())
        obj.put("tiltDeadzoneDeg", s.tiltDeadzoneDeg.toDouble())
        obj.put("tiltAntiDeadzone", s.tiltAntiDeadzone.toDouble())
        obj.put("tiltExponent", s.tiltExponent.toDouble())
        obj.put("tiltCurveType", s.tiltCurveType.name)
        obj.put("tiltSCurveMix", s.tiltSCurveMix.toDouble())
        obj.put("tiltInvertSteer", s.tiltInvertSteer)
        obj.put("tiltSteeringPlane", s.tiltSteeringPlane.name)
        obj.put("tiltFilterMode", s.tiltFilterMode.name)
        obj.put("tiltMinCutoffHz", s.tiltMinCutoffHz.toDouble())
        obj.put("tiltBeta", s.tiltBeta.toDouble())
        obj.put("tiltMaxCutoffHz", s.tiltMaxCutoffHz.toDouble())
        obj.put("tiltTremorGateDps", s.tiltTremorGateDps.toDouble())
        obj.put("tiltRtcBoost", s.tiltRtcBoost.toDouble())
        obj.put("tiltAnchorTauGSec", s.tiltAnchorTauGSec.toDouble())
        obj.put("tiltVqfTauAccSec", s.tiltVqfTauAccSec.toDouble())
        obj.put("tiltNotchEnabled", s.tiltNotchEnabled)
        obj.put("tiltNotchFreqHz", s.tiltNotchFreqHz.toDouble())
        obj.put("tiltNotchQ", s.tiltNotchQ.toDouble())
        obj.put("tiltLeadCompMs", s.tiltLeadCompMs.toDouble())
        obj.put("tiltConfigVersion", s.tiltConfigVersion)
        obj.put("switchSwapFaceButtons", s.switchSwapFaceButtons)
        obj.put("chordIntervalMs", s.chordIntervalMs)
        obj.put("hapticsEnabled", s.hapticsEnabled)
        obj.put("soundProfile", s.soundProfile.name)
        obj.put("gamepadGlyphStyle", s.gamepadGlyphStyle.name)
        obj.put("gamepadLayoutPreset", s.gamepadLayoutPreset.name)
        obj.put("keepScreenOn", s.keepScreenOn)
        // Always boot awake so users are never locked into a 1% brightness dim screen on relaunch.
        obj.put("oledDimMode", false)
        obj.put("savedWifiHost", s.savedWifiHost)
        obj.put("savedTailscaleIp", s.savedTailscaleIp)
        obj.put("savedPin", encodedPin)
        obj.put("savedWolMac", s.savedWolMac)
        obj.put("wifiPort", s.wifiPort)
        obj.put("usbPort", s.usbPort)
        val keysArr = JSONArray()
        for (k in s.imeQuickBarKeys) keysArr.put(k)
        obj.put("imeQuickBarKeys", keysArr)
        obj.put("updateMode", s.updateMode.name)
        obj.put("lastUpdateCheckMs", s.lastUpdateCheckMs)
        return obj
    }

    private fun decodeSettings(obj: JSONObject): FlipPadSettings {
        val defaults = FlipPadSettings()
        val keysArr = obj.optJSONArray("imeQuickBarKeys")
        val quickKeys = if (keysArr != null && keysArr.length() > 0) {
            buildList {
                for (i in 0 until keysArr.length()) {
                    val v = keysArr.optString(i, "").trim()
                    if (v.isNotEmpty()) add(v)
                }
            }.ifEmpty { defaults.imeQuickBarKeys }
        } else {
            defaults.imeQuickBarKeys
        }

        val savedTiltVer = obj.optInt("tiltConfigVersion", 1)
        val rawAntiDz = obj.optDouble("tiltAntiDeadzone", defaults.tiltAntiDeadzone.toDouble()).toFloat()
        val rawMaxDeg = obj.optDouble("tiltMaxAngleDeg", defaults.tiltMaxAngleDeg.toDouble()).toFloat()
        val rawDzDeg = obj.optDouble("tiltDeadzoneDeg", defaults.tiltDeadzoneDeg.toDouble()).toFloat()
        val rawExp = obj.optDouble("tiltExponent", defaults.tiltExponent.toDouble()).toFloat()
        // v1->v2 migration: replace legacy hardcoded 0.26 default with analog-clean 0.0 (keep custom values).
        val migratedAntiDz = if (savedTiltVer < 2 && kotlin.math.abs(rawAntiDz - 0.26f) < 0.005f) {
            0.0f
        } else {
            rawAntiDz
        }
        val legacyCustomCurve = savedTiltVer < 2 && (
            kotlin.math.abs(rawMaxDeg - defaults.tiltMaxAngleDeg) > 0.5f ||
                kotlin.math.abs(rawDzDeg - defaults.tiltDeadzoneDeg) > 0.1f ||
                kotlin.math.abs(rawExp - defaults.tiltExponent) > 0.05f
            )
        val resolvedRacingPreset = if (legacyCustomCurve && obj.optString("racingGyroPreset").isBlank()) {
            RacingGyroPreset.CUSTOM
        } else {
            enumOrDefault(obj.optString("racingGyroPreset"), defaults.racingGyroPreset)
        }

        return sanitize(
            FlipPadSettings(
                targetOs = enumOrDefault(obj.optString("targetOs"), defaults.targetOs),
                descriptorProfile = enumOrDefault(obj.optString("descriptorProfile"), defaults.descriptorProfile),
                pointerSensitivity = obj.optDouble("pointerSensitivity", defaults.pointerSensitivity.toDouble()).toFloat(),
                scrollSensitivity = obj.optDouble("scrollSensitivity", defaults.scrollSensitivity.toDouble()).toFloat(),
                gyroSensitivity = obj.optDouble("gyroSensitivity", defaults.gyroSensitivity.toDouble()).toFloat(),
                gyroDeadzone = obj.optDouble("gyroDeadzoneDegPerSec", defaults.gyroDeadzone.toDouble()).toFloat(),
                gyroAccel = obj.optDouble("gyroAccel", defaults.gyroAccel.toDouble()).toFloat(),
                gyroInvertX = obj.optBoolean("gyroInvertX", defaults.gyroInvertX),
                gyroInvertY = obj.optBoolean("gyroInvertY", defaults.gyroInvertY),
                gyroBiasX = obj.optDouble("gyroBiasX", defaults.gyroBiasX.toDouble()).toFloat(),
                gyroBiasY = obj.optDouble("gyroBiasY", defaults.gyroBiasY.toDouble()).toFloat(),
                gyroBiasZ = obj.optDouble("gyroBiasZ", defaults.gyroBiasZ.toDouble()).toFloat(),
                gyroSpace = enumOrDefault(obj.optString("gyroSpace"), defaults.gyroSpace),
                gyroFilterMode = enumOrDefault(obj.optString("gyroFilterMode"), defaults.gyroFilterMode),
                gyroVerticalScale = obj.optDouble("gyroVerticalScale", defaults.gyroVerticalScale.toDouble()).toFloat(),
                gyroSmoothThresholdDps = obj.optDouble("gyroSmoothThresholdDps", defaults.gyroSmoothThresholdDps.toDouble()).toFloat(),
                gyroLeadCompMs = obj.optDouble("gyroLeadCompMs", defaults.gyroLeadCompMs.toDouble()).toFloat(),
                gyroTriggerDampening = obj.optDouble("gyroTriggerDampening", defaults.gyroTriggerDampening.toDouble()).toFloat(),
                gyroClickFreeze = obj.optBoolean("gyroClickFreeze", defaults.gyroClickFreeze),
                gamepadGyroMode = enumOrDefault(obj.optString("gamepadGyroMode"), defaults.gamepadGyroMode),
                priorNonRacingGyroMode = enumOrDefault(obj.optString("priorNonRacingGyroMode"), defaults.priorNonRacingGyroMode),
                gyroActivationMode = enumOrDefault(obj.optString("gyroActivationMode"), defaults.gyroActivationMode),
                gyroAutoSleepFlat = obj.optBoolean("gyroAutoSleepFlat", defaults.gyroAutoSleepFlat),
                dsuStreamEnabled = obj.optBoolean("dsuStreamEnabled", defaults.dsuStreamEnabled),
                racingGyroPreset = resolvedRacingPreset,
                tiltMaxAngleDeg = rawMaxDeg,
                tiltDeadzoneDeg = rawDzDeg,
                tiltAntiDeadzone = migratedAntiDz,
                tiltExponent = rawExp,
                tiltCurveType = enumOrDefault(obj.optString("tiltCurveType"), defaults.tiltCurveType),
                tiltSCurveMix = obj.optDouble("tiltSCurveMix", defaults.tiltSCurveMix.toDouble()).toFloat(),
                tiltInvertSteer = obj.optBoolean("tiltInvertSteer", defaults.tiltInvertSteer),
                tiltSteeringPlane = enumOrDefault(obj.optString("tiltSteeringPlane"), defaults.tiltSteeringPlane),
                tiltFilterMode = enumOrDefault(obj.optString("tiltFilterMode"), defaults.tiltFilterMode),
                tiltMinCutoffHz = obj.optDouble("tiltMinCutoffHz", defaults.tiltMinCutoffHz.toDouble()).toFloat(),
                tiltBeta = obj.optDouble("tiltBeta", defaults.tiltBeta.toDouble()).toFloat(),
                tiltMaxCutoffHz = obj.optDouble("tiltMaxCutoffHz", defaults.tiltMaxCutoffHz.toDouble()).toFloat(),
                tiltTremorGateDps = obj.optDouble("tiltTremorGateDps", defaults.tiltTremorGateDps.toDouble()).toFloat(),
                tiltRtcBoost = obj.optDouble("tiltRtcBoost", defaults.tiltRtcBoost.toDouble()).toFloat(),
                tiltAnchorTauGSec = obj.optDouble("tiltAnchorTauGSec", defaults.tiltAnchorTauGSec.toDouble()).toFloat(),
                tiltVqfTauAccSec = obj.optDouble("tiltVqfTauAccSec", defaults.tiltVqfTauAccSec.toDouble()).toFloat(),
                tiltNotchEnabled = obj.optBoolean("tiltNotchEnabled", defaults.tiltNotchEnabled),
                tiltNotchFreqHz = obj.optDouble("tiltNotchFreqHz", defaults.tiltNotchFreqHz.toDouble()).toFloat(),
                tiltNotchQ = obj.optDouble("tiltNotchQ", defaults.tiltNotchQ.toDouble()).toFloat(),
                tiltLeadCompMs = obj.optDouble("tiltLeadCompMs", defaults.tiltLeadCompMs.toDouble()).toFloat(),
                tiltConfigVersion = FlipPadSettings.CURRENT_TILT_CONFIG_VERSION,
                switchSwapFaceButtons = obj.optBoolean("switchSwapFaceButtons", defaults.switchSwapFaceButtons),
                chordIntervalMs = obj.optLong("chordIntervalMs", defaults.chordIntervalMs),
                hapticsEnabled = obj.optBoolean("hapticsEnabled", defaults.hapticsEnabled),
                soundProfile = enumOrDefault(obj.optString("soundProfile"), defaults.soundProfile),
                gamepadGlyphStyle = enumOrDefault(obj.optString("gamepadGlyphStyle"), defaults.gamepadGlyphStyle),
                gamepadLayoutPreset = enumOrDefault(obj.optString("gamepadLayoutPreset"), defaults.gamepadLayoutPreset),
                keepScreenOn = obj.optBoolean("keepScreenOn", defaults.keepScreenOn),
                oledDimMode = false,
                savedWifiHost = obj.optString("savedWifiHost", defaults.savedWifiHost),
                savedTailscaleIp = obj.optString("savedTailscaleIp", defaults.savedTailscaleIp),
                savedPin = secretBox.decryptOrNull(obj.optString("savedPin", defaults.savedPin)) ?: "",
                savedWolMac = obj.optString("savedWolMac", defaults.savedWolMac),
                wifiPort = obj.optInt("wifiPort", defaults.wifiPort),
                usbPort = obj.optInt("usbPort", defaults.usbPort),
                imeQuickBarKeys = quickKeys,
                updateMode = enumOrDefault(obj.optString("updateMode"), defaults.updateMode),
                lastUpdateCheckMs = obj.optLong("lastUpdateCheckMs", defaults.lastUpdateCheckMs),
            )
        )
    }

    private fun encodeMacros(list: List<MacroPreset>): JSONArray {
        val arr = JSONArray()
        for (m in list) {
            val obj = JSONObject()
            obj.put("id", m.id)
            obj.put("name", m.name)
            obj.put("sequence", m.sequence)
            obj.put("category", m.category)
            obj.put("isBuiltIn", m.isBuiltIn)
            obj.put("icon", m.icon)
            arr.put(obj)
        }
        return arr
    }

    private fun decodeMacros(arr: JSONArray): List<MacroPreset> = buildList {
        for (i in 0 until arr.length().coerceAtMost(MAX_MACROS)) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim().take(64)
            val name = obj.optString("name", "").trim().take(64)
            val seq = obj.optString("sequence", "").take(MAX_MACRO_SEQUENCE_LEN)
            if (id.isEmpty() || name.isEmpty()) continue
            add(
                MacroPreset(
                    id = id,
                    name = name,
                    sequence = seq,
                    category = obj.optString("category", "Custom").take(32).ifBlank { "Custom" },
                    isBuiltIn = obj.optBoolean("isBuiltIn", false),
                    icon = obj.optString("icon", "bolt").take(32).ifBlank { "bolt" },
                )
            )
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        private const val PREFS_NAME = "flippad_prefs"
        private const val KEY_SETTINGS = "settings_json"
        private const val KEY_MACROS = "custom_macros_json"
        private const val KEY_ACTIVE_LAYOUTS = "active_layouts_json"
        private const val KEY_CUSTOM_LAYOUTS = "custom_layouts_json"
        private const val KEY_HOST_PROFILES = "host_profiles_json"
        private const val KEY_DEVICE_ID = "device_id"
        private const val EXPORT_SCHEMA_VERSION = 2
        const val MAX_IMPORT_BYTES = 256 * 1024
        private const val MAX_MACROS = 128
        private const val MAX_MACRO_SEQUENCE_LEN = 2048
        private const val MAX_CUSTOM_LAYOUTS = 32
        private const val MAX_HOST_PROFILES = 64
        private const val MAX_PROFILE_NAME_LEN = 128
        private const val MAX_QUICK_BAR_KEYS = 64
    }
}

internal interface SecretBox {
    fun encryptOrNull(plain: String): String?
    fun decryptOrNull(stored: String): String?
}

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM wrapper for sensitive preferences (PIN & authTokens).
 * Returns `null` on KeyStore failure so callers NEVER silently overwrite stored secrets with `""`.
 */
private object KeystoreSecretBox : SecretBox {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "flippad_prefs_aes_v1"
    private const val PREFIX = "encv1:"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    @Synchronized
    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        gen.generateKey()
    }.getOrNull()

    override fun encryptOrNull(plain: String): String? {
        if (plain.isEmpty()) return ""
        val key = getOrCreateKey() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            iv.copyInto(combined, 0)
            ct.copyInto(combined, iv.size)
            PREFIX + Base64.getEncoder().encodeToString(combined)
        }.getOrNull()
    }

    override fun decryptOrNull(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return stored
        val key = getOrCreateKey() ?: return null
        return runCatching {
            val raw = Base64.getDecoder().decode(stored.removePrefix(PREFIX))
            if (raw.size <= IV_LEN) return null
            val iv = raw.copyOfRange(0, IV_LEN)
            val ct = raw.copyOfRange(IV_LEN, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }
}
