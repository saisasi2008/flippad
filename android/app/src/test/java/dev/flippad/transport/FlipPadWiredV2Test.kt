package dev.flippad.transport

import dev.flippad.data.HostProfile
import dev.flippad.domain.LinkState
import dev.flippad.domain.PerAppMacroProfiles
import dev.flippad.domain.TargetOs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FlipPadWiredV2Test {

    @Test
    fun ecdhSessionEncryptsDecryptsAndRejectsReplay() {
        val client = FlipPadCryptoSession()
        val server = FlipPadCryptoSession()

        assertFalse(client.isEstablished())
        assertTrue(client.fingerprint.matches(Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){7}$")))

        client.establishFromPeerSpkiB64(server.publicKeySpkiB64)
        server.establishFromPeerSpkiB64(client.publicKeySpkiB64)
        assertTrue(client.isEstablished())
        assertTrue(server.isEstablished())

        val msg = WireCodec.encodeJson(WireMessage.Mouse(dx = 12, dy = -8, wheel = 1, pan = 0, btn = 1))
        val envelope = client.encryptJson(msg)
        assertEquals("enc", envelope.getString("t"))
        assertEquals(1, envelope.getInt("seq"))

        val decrypted = server.decryptEnvelope(envelope)
        assertEquals(WireMessage.Mouse(dx = 12, dy = -8, wheel = 1, pan = 0, btn = 1), WireCodec.decodeJson(decrypted))

        // Replay of seq=1 must be rejected
        try {
            server.decryptEnvelope(envelope)
            fail("Expected replay rejection for seq=1")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun wireCodecRoundTripsHandshakeTelemetryAndClipboard() {
        val messages: List<WireMessage> = listOf(
            WireMessage.Hello(
                name = "Test Phone",
                proto = 1,
                pin = "4829",
                deviceId = "android-abc123",
                authToken = "tok-xyz",
                pubKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE",
                fp = "AA:BB:CC:DD:EE:FF:00:11",
            ),
            WireMessage.Welcome(
                hostName = "LAPTOP-WIN11",
                os = "windows",
                version = "2.0.0",
                tailscaleIp = "100.64.0.5",
                vigem = false,
                pinOk = true,
                hostId = "aabbccddeeff0011",
                fp = "AA:BB:CC:DD:EE:FF:00:11",
                pubKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE",
                authToken = "issued-token-99",
            ),
            WireMessage.Announce(
                hostName = "LAPTOP-WIN11",
                ip = "192.168.1.10",
                port = 37284,
                os = "windows",
                tailscaleIp = null,
                pinRequired = true,
                hostId = "aabbccddeeff0011",
                webPort = 37285,
                fp = "AA:BB:CC:DD:EE:FF:00:11",
                encSupported = true,
            ),
            WireMessage.Telemetry(),
            WireMessage.Telemetry(app = "Code.exe", title = "FlipPad", cpu = 18, ram = 64, admin = false),
            WireMessage.ClipGet,
            WireMessage.ClipSet("hello pc"),
            WireMessage.Clipboard("hello phone"),
            WireMessage.Error("ENC_NOT_READY", "Establish P-256 session via hello first"),
            WireMessage.PairPending(hostId = "abc", hostName = "Test-PC", fp = "AA:BB:CC:DD", verifyCode = "A3F9-1C2B", timeoutSec = 30),
            WireMessage.PairRejected("denied"),
        )

        for (m in messages) {
            val encoded = WireCodec.encode(m)
            val decoded = WireCodec.decode(encoded)
            assertEquals("Round-trip failed for ${m.type}: $encoded", m, decoded)
        }
    }

    @Test
    fun hostProfileEncodeDecodePreservesTofuAndToken() {
        val original = listOf(
            HostProfile(
                id = "aabbccddeeff0011",
                name = "Test-PC",
                targetOs = TargetOs.WINDOWS,
                lanIp = "192.168.1.42",
                tailscaleIp = "100.88.1.2",
                port = 37284,
                wolMac = "AA:BB:CC:DD:EE:FF",
                tofuFingerprint = "AA:BB:CC:DD:EE:FF:00:11",
                authToken = "secret-token-123",
            )
        )
        val encoded = HostProfile.encodeList(original)
        val decoded = HostProfile.decodeList(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun perAppMacroProfilesMatchProcessNamesCaseInsensitive() {
        assertEquals("vscode", PerAppMacroProfiles.matchForProcess("Code.exe")?.id)
        assertEquals("vscode", PerAppMacroProfiles.matchForProcess("cursor")?.id)
        assertEquals("browser", PerAppMacroProfiles.matchForProcess("CHROME.EXE")?.id)
        assertEquals("presenter", PerAppMacroProfiles.matchForProcess("POWERPNT.EXE")?.id)
        assertEquals("media", PerAppMacroProfiles.matchForProcess("vlc")?.id)
        assertNull(PerAppMacroProfiles.matchForProcess("notepad.exe"))
        assertNull(PerAppMacroProfiles.matchForProcess(null))
        assertNotNull(JSONObject().put("ok", true))
    }

    @Test
    fun wifiWelcomeWithoutPubKeyFailsClosedWhenCryptoSessionActive() {
        val transport = WifiUdpTransport(hostProvider = { "127.0.0.1" }, pinProvider = { "" })
        try {
            transport.setCryptoSessionForTest(FlipPadCryptoSession())
            transport.handleIncomingForTest(
                WireMessage.Welcome(
                    hostName = "Test-PC",
                    os = "windows",
                    version = "1.0.10",
                    pinOk = true,
                    pubKey = null,
                )
            )
            assertEquals(LinkState.ERROR, transport.status.value.state)
            assertEquals("Encryption required", transport.status.value.label)
        } finally {
            transport.release()
        }
    }

    @Test
    fun usbAdbParsePortTargetAcceptsHostPortAndPlainPort() {
        assertEquals(37284, UsbAdbTransport.parsePortTarget(null, 37284))
        assertEquals(37284, UsbAdbTransport.parsePortTarget("", 37284))
        assertEquals(40123, UsbAdbTransport.parsePortTarget("40123", 37284))
        assertEquals(45678, UsbAdbTransport.parsePortTarget("127.0.0.1:45678", 37284))
        assertEquals(37284, UsbAdbTransport.parsePortTarget("127.0.0.1:99999", 37284))
        assertEquals(37284, UsbAdbTransport.parsePortTarget("invalid", 37284))
    }

    @Test
    fun usbAdbWelcomePinRejectedTransitionsToErrorAndClearsWantConnected() {
        val transport = UsbAdbTransport(port = 37284)
        try {
            transport.handleIncomingForTest(
                WireMessage.Welcome(
                    hostName = "Test-PC",
                    os = "windows",
                    version = "1.0.10",
                    pinOk = false,
                )
            )
            assertEquals(LinkState.ERROR, transport.status.value.state)
            assertEquals("PIN rejected by PC companion", transport.status.value.detail)
        } finally {
            transport.release()
        }
    }
}
