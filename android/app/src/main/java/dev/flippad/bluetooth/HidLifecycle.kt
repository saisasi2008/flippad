package dev.flippad.bluetooth

import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.LinkState
import dev.flippad.domain.TransportMode
import dev.flippad.domain.TransportStatus

sealed interface HidLifecycleState {
    data object Idle : HidLifecycleState
    data object BindingProxy : HidLifecycleState
    data object Registering : HidLifecycleState
    data object Registered : HidLifecycleState
    data class Connecting(val hostAddress: String, val hostName: String) : HidLifecycleState
    data class Connected(val hostAddress: String, val hostName: String) : HidLifecycleState
    data class Error(
        val failure: HidFailure,
        val message: String,
        val hint: String? = null,
    ) : HidLifecycleState
}

enum class HidFailure {
    BLUETOOTH_UNSUPPORTED,
    BLUETOOTH_DISABLED,
    PERMISSION_DENIED,
    HID_PROFILE_UNAVAILABLE,
    APP_REGISTRATION_FAILED,
    DESCRIPTOR_REJECTED,
    CONNECT_TIMEOUT,
    HOST_DISCONNECTED,
    OEM_INCOMPATIBLE,
    SECURITY_EXCEPTION,
}

data class RetryDecision(
    val shouldRetry: Boolean,
    val delayMs: Long = 0L,
    val nextProfile: HidDescriptorProfile? = null,
    val userHint: String? = null,
)

enum class RegisterAction {
    BIND_PROXY,
    REGISTER_NEW,
    UNREGISTER_AND_REREGISTER,
    WAIT_IN_FLIGHT,
    ALREADY_READY,
}

object HidRetryPolicy {
    const val MAX_AUTO_RETRIES: Int = 3
    private const val BASE_DELAY_MS: Long = 1_000L
    private const val MAX_DELAY_MS: Long = 8_000L
    const val FAST_REJECTION_THRESHOLD_MS: Long = 1_500L

    /**
     * Guards against calling `BluetoothHidDevice.registerApp()` while the app is
     * already registered or registering. On Android 11 AOSP `HidDeviceService`,
     * `mUserUid != 0` rejects even the same app's UID with `return false`.
     */
    fun decideRegisterAction(
        hasProxy: Boolean,
        isRegistered: Boolean,
        registeredProfile: HidDescriptorProfile?,
        desiredProfile: HidDescriptorProfile,
        isRegistering: Boolean,
        isConnected: Boolean,
        forceReregister: Boolean = false,
    ): RegisterAction = when {
        !hasProxy -> RegisterAction.BIND_PROXY
        isConnected && !forceReregister && registeredProfile == desiredProfile ->
            RegisterAction.ALREADY_READY
        isRegistered && registeredProfile == desiredProfile && !forceReregister ->
            RegisterAction.ALREADY_READY
        isRegistered && (registeredProfile != desiredProfile || forceReregister) ->
            RegisterAction.UNREGISTER_AND_REREGISTER
        isRegistering -> RegisterAction.WAIT_IN_FLIGHT
        else -> RegisterAction.REGISTER_NEW
    }

    fun backoffDelayMs(attempt: Int): Long {
        val safeAttempt = attempt.coerceAtLeast(1)
        val shift = (safeAttempt - 1).coerceAtMost(4)
        return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
    }

    fun decide(
        failure: HidFailure,
        attempt: Int,
        currentProfile: HidDescriptorProfile,
        elapsedRegistrationMs: Long = 0L,
    ): RetryDecision = when (failure) {
        HidFailure.BLUETOOTH_UNSUPPORTED -> RetryDecision(
            shouldRetry = false,
            userHint = "This device does not support Bluetooth. Switch to Wi-Fi / Tailscale or USB ADB.",
        )

        HidFailure.BLUETOOTH_DISABLED -> RetryDecision(
            shouldRetry = false,
            userHint = "Turn on Bluetooth on your phone, then tap Register / Reconnect.",
        )

        HidFailure.PERMISSION_DENIED,
        HidFailure.SECURITY_EXCEPTION,
        -> RetryDecision(
            shouldRetry = false,
            userHint = "Allow Nearby Devices / Bluetooth permission in Android Settings.",
        )

        HidFailure.HID_PROFILE_UNAVAILABLE -> RetryDecision(
            shouldRetry = false,
            userHint = "Android HID Device profile is unavailable on this ROM. Use Wi-Fi UDP or USB ADB instead.",
        )

        HidFailure.OEM_INCOMPATIBLE -> RetryDecision(
            shouldRetry = false,
            userHint = "Bluetooth HID was rejected by this OEM Bluetooth stack. Try Mouse+KB+Media profile or switch to Wi-Fi / USB ADB.",
        )

        HidFailure.DESCRIPTOR_REJECTED -> {
            if (currentProfile == HidDescriptorProfile.COMBO_ALL) {
                RetryDecision(
                    shouldRetry = true,
                    delayMs = backoffDelayMs(attempt.coerceAtLeast(1)),
                    nextProfile = HidDescriptorProfile.MOUSE_KB_MEDIA,
                    userHint = "Retrying with lighter Mouse+KB+Media HID descriptor for compatibility.",
                )
            } else {
                RetryDecision(
                    shouldRetry = false,
                    userHint = "Host or ROM rejected both HID descriptors. Switch to Wi-Fi UDP or USB ADB.",
                )
            }
        }

        HidFailure.APP_REGISTRATION_FAILED -> {
            val fastFail = elapsedRegistrationMs in 1L..FAST_REJECTION_THRESHOLD_MS
            when {
                currentProfile == HidDescriptorProfile.COMBO_ALL && (fastFail || attempt >= 1) -> RetryDecision(
                    shouldRetry = true,
                    delayMs = backoffDelayMs(attempt.coerceAtLeast(1)),
                    nextProfile = HidDescriptorProfile.MOUSE_KB_MEDIA,
                    userHint = "Combo HID descriptor failed to register. Falling back to Mouse+KB+Media profile.",
                )
                attempt < MAX_AUTO_RETRIES -> RetryDecision(
                    shouldRetry = true,
                    delayMs = backoffDelayMs(attempt + 1),
                    userHint = "Retrying Bluetooth HID registration...",
                )
                else -> RetryDecision(
                    shouldRetry = false,
                    userHint = "HID registration kept failing. Toggle Bluetooth off/on or use Wi-Fi / USB ADB.",
                )
            }
        }

        HidFailure.CONNECT_TIMEOUT -> {
            if (attempt < MAX_AUTO_RETRIES) {
                RetryDecision(
                    shouldRetry = true,
                    delayMs = backoffDelayMs(attempt + 1),
                    userHint = "Reconnecting to host PC...",
                )
            } else {
                RetryDecision(
                    shouldRetry = false,
                    userHint = "PC did not accept HID connection. Remove old pairing on PC and pair again.",
                )
            }
        }

        HidFailure.HOST_DISCONNECTED -> {
            if (attempt < MAX_AUTO_RETRIES) {
                RetryDecision(
                    shouldRetry = true,
                    delayMs = backoffDelayMs(attempt + 1),
                    userHint = "Connection dropped. Attempting auto-reconnect...",
                )
            } else {
                RetryDecision(
                    shouldRetry = false,
                    userHint = "Disconnected from host. Tap Connect to retry.",
                )
            }
        }
    }

    fun toLinkState(state: HidLifecycleState): LinkState = when (state) {
        HidLifecycleState.Idle,
        HidLifecycleState.Registered,
        -> LinkState.IDLE

        HidLifecycleState.BindingProxy,
        HidLifecycleState.Registering,
        is HidLifecycleState.Connecting,
        -> LinkState.CONNECTING

        is HidLifecycleState.Connected -> LinkState.CONNECTED
        is HidLifecycleState.Error -> LinkState.ERROR
    }

    fun toTransportStatus(
        state: HidLifecycleState,
        profile: HidDescriptorProfile,
    ): TransportStatus {
        val profileTag = when (profile) {
            HidDescriptorProfile.COMBO_ALL -> "Combo"
            HidDescriptorProfile.MOUSE_KB_MEDIA -> "KB+Mouse"
        }
        return when (state) {
            HidLifecycleState.Idle -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.IDLE,
                label = "BT Idle",
                detail = "Profile: $profileTag",
            )
            HidLifecycleState.BindingProxy -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.CONNECTING,
                label = "BT Binding",
                detail = "Opening HID profile proxy",
            )
            HidLifecycleState.Registering -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.CONNECTING,
                label = "BT Registering",
                detail = "Registering $profileTag SDP",
            )
            HidLifecycleState.Registered -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.IDLE,
                label = "BT Ready",
                detail = "SDP active ($profileTag)",
            )
            is HidLifecycleState.Connecting -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.CONNECTING,
                label = "BT Linking",
                detail = "Connecting to ${state.hostName}",
            )
            is HidLifecycleState.Connected -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.CONNECTED,
                label = state.hostName,
                detail = "${state.hostAddress} ($profileTag)",
            )
            is HidLifecycleState.Error -> TransportStatus(
                mode = TransportMode.BLUETOOTH_HID,
                state = LinkState.ERROR,
                label = "BT Error",
                detail = state.message,
                incompatibilityHint = state.hint,
            )
        }
    }
}
