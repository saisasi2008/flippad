package dev.flippad.bluetooth

import dev.flippad.domain.HidDescriptorProfile
import dev.flippad.domain.LinkState
import dev.flippad.domain.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidLifecycleTest {

    @Test
    fun backoffFollowsExponentialScheduleWithCap() {
        assertEquals(1_000L, HidRetryPolicy.backoffDelayMs(1))
        assertEquals(2_000L, HidRetryPolicy.backoffDelayMs(2))
        assertEquals(4_000L, HidRetryPolicy.backoffDelayMs(3))
        assertEquals(8_000L, HidRetryPolicy.backoffDelayMs(4))
        assertEquals(8_000L, HidRetryPolicy.backoffDelayMs(10))
    }

    @Test
    fun descriptorFallbackMovesComboAllToMouseKbMedia() {
        val decision = HidRetryPolicy.decide(
            failure = HidFailure.DESCRIPTOR_REJECTED,
            attempt = 0,
            currentProfile = HidDescriptorProfile.COMBO_ALL,
        )
        assertTrue(decision.shouldRetry)
        assertEquals(HidDescriptorProfile.MOUSE_KB_MEDIA, decision.nextProfile)
        assertNotNull(decision.userHint)

        val second = HidRetryPolicy.decide(
            failure = HidFailure.DESCRIPTOR_REJECTED,
            attempt = 1,
            currentProfile = HidDescriptorProfile.MOUSE_KB_MEDIA,
        )
        assertFalse(second.shouldRetry)
        assertNull(second.nextProfile)
        assertNotNull(second.userHint)
    }

    @Test
    fun fastRegistrationFailureFallsBackToMouseKbMedia() {
        val decision = HidRetryPolicy.decide(
            failure = HidFailure.APP_REGISTRATION_FAILED,
            attempt = 0,
            currentProfile = HidDescriptorProfile.COMBO_ALL,
            elapsedRegistrationMs = 300L,
        )
        assertTrue(decision.shouldRetry)
        assertEquals(HidDescriptorProfile.MOUSE_KB_MEDIA, decision.nextProfile)
    }

    @Test
    fun nonRetryableFailuresProvideActionableHints() {
        val fatalFailures = listOf(
            HidFailure.BLUETOOTH_UNSUPPORTED,
            HidFailure.BLUETOOTH_DISABLED,
            HidFailure.PERMISSION_DENIED,
            HidFailure.HID_PROFILE_UNAVAILABLE,
            HidFailure.OEM_INCOMPATIBLE,
            HidFailure.SECURITY_EXCEPTION,
        )
        for (failure in fatalFailures) {
            val decision = HidRetryPolicy.decide(failure, attempt = 0, currentProfile = HidDescriptorProfile.COMBO_ALL)
            assertFalse("Expected $failure to be non-retryable", decision.shouldRetry)
            assertFalse("Expected hint for $failure", decision.userHint.isNullOrBlank())
        }
    }

    @Test
    fun disconnectAndTimeoutRespectMaxAutoRetries() {
        assertTrue(HidRetryPolicy.decide(HidFailure.HOST_DISCONNECTED, 0, HidDescriptorProfile.COMBO_ALL).shouldRetry)
        assertTrue(HidRetryPolicy.decide(HidFailure.HOST_DISCONNECTED, 2, HidDescriptorProfile.COMBO_ALL).shouldRetry)
        assertFalse(HidRetryPolicy.decide(HidFailure.HOST_DISCONNECTED, 3, HidDescriptorProfile.COMBO_ALL).shouldRetry)

        assertTrue(HidRetryPolicy.decide(HidFailure.CONNECT_TIMEOUT, 0, HidDescriptorProfile.MOUSE_KB_MEDIA).shouldRetry)
        assertFalse(HidRetryPolicy.decide(HidFailure.CONNECT_TIMEOUT, 3, HidDescriptorProfile.MOUSE_KB_MEDIA).shouldRetry)
    }

    @Test
    fun mapsLifecycleStatesToLinkStatesAndTransportStatus() {
        assertEquals(LinkState.IDLE, HidRetryPolicy.toLinkState(HidLifecycleState.Idle))
        assertEquals(LinkState.IDLE, HidRetryPolicy.toLinkState(HidLifecycleState.Registered))
        assertEquals(LinkState.CONNECTING, HidRetryPolicy.toLinkState(HidLifecycleState.BindingProxy))
        assertEquals(LinkState.CONNECTING, HidRetryPolicy.toLinkState(HidLifecycleState.Registering))
        assertEquals(LinkState.CONNECTING, HidRetryPolicy.toLinkState(HidLifecycleState.Connecting("AA:BB", "PC")))
        assertEquals(LinkState.CONNECTED, HidRetryPolicy.toLinkState(HidLifecycleState.Connected("AA:BB", "PC")))
        assertEquals(LinkState.ERROR, HidRetryPolicy.toLinkState(HidLifecycleState.Error(HidFailure.OEM_INCOMPATIBLE, "fail", "hint")))

        val connected = HidRetryPolicy.toTransportStatus(
            HidLifecycleState.Connected("AA:BB:CC:DD:EE:FF", "MyPC"),
            HidDescriptorProfile.COMBO_ALL,
        )
        assertEquals(TransportMode.BLUETOOTH_HID, connected.mode)
        assertEquals(LinkState.CONNECTED, connected.state)
        assertEquals("MyPC", connected.label)
        assertNull(connected.incompatibilityHint)

        val err = HidRetryPolicy.toTransportStatus(
            HidLifecycleState.Error(HidFailure.HID_PROFILE_UNAVAILABLE, "No HID", "Switch to Wi-Fi"),
            HidDescriptorProfile.MOUSE_KB_MEDIA,
        )
        assertEquals(LinkState.ERROR, err.state)
        assertEquals("Switch to Wi-Fi", err.incompatibilityHint)
    }

    @Test
    fun decideRegisterActionPreventsDuplicateRegisterAppCalls() {
        assertEquals(
            RegisterAction.BIND_PROXY,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = false,
                isRegistered = false,
                registeredProfile = null,
                desiredProfile = HidDescriptorProfile.COMBO_ALL,
                isRegistering = false,
                isConnected = false,
            ),
        )
        assertEquals(
            RegisterAction.ALREADY_READY,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = true,
                isRegistered = true,
                registeredProfile = HidDescriptorProfile.COMBO_ALL,
                desiredProfile = HidDescriptorProfile.COMBO_ALL,
                isRegistering = false,
                isConnected = false,
            ),
        )
        assertEquals(
            RegisterAction.UNREGISTER_AND_REREGISTER,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = true,
                isRegistered = true,
                registeredProfile = HidDescriptorProfile.COMBO_ALL,
                desiredProfile = HidDescriptorProfile.COMBO_ALL,
                isRegistering = false,
                isConnected = false,
                forceReregister = true,
            ),
        )
        assertEquals(
            RegisterAction.UNREGISTER_AND_REREGISTER,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = true,
                isRegistered = true,
                registeredProfile = HidDescriptorProfile.COMBO_ALL,
                desiredProfile = HidDescriptorProfile.MOUSE_KB_MEDIA,
                isRegistering = false,
                isConnected = false,
            ),
        )
        assertEquals(
            RegisterAction.WAIT_IN_FLIGHT,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = true,
                isRegistered = false,
                registeredProfile = null,
                desiredProfile = HidDescriptorProfile.COMBO_ALL,
                isRegistering = true,
                isConnected = false,
            ),
        )
        assertEquals(
            RegisterAction.REGISTER_NEW,
            HidRetryPolicy.decideRegisterAction(
                hasProxy = true,
                isRegistered = false,
                registeredProfile = null,
                desiredProfile = HidDescriptorProfile.COMBO_ALL,
                isRegistering = false,
                isConnected = false,
            ),
        )
    }
}
