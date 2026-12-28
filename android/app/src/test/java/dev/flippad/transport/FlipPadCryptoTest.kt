package dev.flippad.transport

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class FlipPadCryptoTest {

    @Test
    fun slidingWindowIs128BitAndRejectsReplayAndOutOfWindow() {
        val client = FlipPadCryptoSession()
        val server = FlipPadCryptoSession()
        client.establishFromPeerSpkiB64(server.publicKeySpkiB64)
        server.establishFromPeerSpkiB64(client.publicKeySpkiB64)

        val envs = (1..140).map { i ->
            client.encryptJson(JSONObject().put("t", "ping").put("ts", i))
        }
        // Jump high water to seq=140
        assertEquals(140, server.decryptEnvelope(envs[139]).getInt("ts"))
        // delta = 64 (seq=76) and delta = 127 (seq=13) MUST succeed under 128-bit window
        assertEquals(76, server.decryptEnvelope(envs[75]).getInt("ts"))
        assertEquals(13, server.decryptEnvelope(envs[12]).getInt("ts"))
        // Replay of seq=76 MUST fail
        try {
            server.decryptEnvelope(envs[75])
            fail("Expected replay rejection for seq=76")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        // delta = 128 (seq=12) MUST fail (outside 128-bit window)
        try {
            server.decryptEnvelope(envs[11])
            fail("Expected too-old rejection for seq=12")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun strictSeqRejectsZeroNegativeStringAndFloat() {
        val client = FlipPadCryptoSession()
        val server = FlipPadCryptoSession()
        client.establishFromPeerSpkiB64(server.publicKeySpkiB64)
        server.establishFromPeerSpkiB64(client.publicKeySpkiB64)

        val base = client.encryptJson(JSONObject().put("t", "ping").put("ts", 1))
        for (bad in listOf(0, -1, "1", 1.5, true)) {
            val env = JSONObject(base.toString()).put("seq", bad)
            try {
                server.decryptEnvelope(env)
                fail("Expected strict seq rejection for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun reestablishingSameSessionInstanceIsRejected() {
        val client = FlipPadCryptoSession()
        val server = FlipPadCryptoSession()
        client.establishFromPeerSpkiB64(server.publicKeySpkiB64)
        try {
            client.establishFromPeerSpkiB64(server.publicKeySpkiB64)
            fail("Expected re-establishment on same FlipPadCryptoSession to throw")
        } catch (_: IllegalArgumentException) {
            // expected
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun verifyCodeIsSymmetricAndVerifyEcdhTranscriptEnforcesPinAndTrim() {
        val fpA = "AA:BB:CC:DD:EE:FF:00:11"
        val fpB = "11:22:33:44:55:66:77:88"
        val code1 = FlipPadCryptoSession.computeVerifyCode(fpA, fpB)
        val code2 = FlipPadCryptoSession.computeVerifyCode(fpB, fpA)
        assertEquals(code1, code2)
        assertTrue(code1.matches(Regex("^[0-9A-F]{4}-[0-9A-F]{4}$")))

        val idKp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val idPubB64 = Base64.getEncoder().encodeToString(idKp.public.encoded)
        val idFp = FlipPadCryptoSession.formatFingerprint(idKp.public.encoded)
        val hostId = "host-01"
        val cPub = "CLIENT_PUB"
        val sPub = "SERVER_PUB"
        val transcript = "flippad-ecdh-v1|$hostId|${idFp.uppercase()}|$cPub|$sPub"
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(idKp.private)
            update(transcript.toByteArray(Charsets.UTF_8))
        }.sign()
        val sigB64 = Base64.getEncoder().encodeToString(sig)

        assertTrue(
            FlipPadCryptoSession.verifyEcdhTranscript(
                identityPubKeySpkiB64 = " $idPubB64 ",
                expectedFingerprint = idFp,
                hostId = hostId,
                clientPubKey = " $cPub ",
                serverPubKey = " $sPub ",
                sigB64 = sigB64,
            )
        )
        assertFalse(
            FlipPadCryptoSession.verifyEcdhTranscript(
                identityPubKeySpkiB64 = idPubB64,
                expectedFingerprint = "00:00:00:00:00:00:00:00",
                hostId = hostId,
                clientPubKey = cPub,
                serverPubKey = sPub,
                sigB64 = sigB64,
            )
        )
        assertFalse(
            FlipPadCryptoSession.verifyEcdhTranscript(
                identityPubKeySpkiB64 = idPubB64,
                expectedFingerprint = idFp,
                hostId = "wrong-host",
                clientPubKey = cPub,
                serverPubKey = sPub,
                sigB64 = sigB64,
            )
        )
    }
}
