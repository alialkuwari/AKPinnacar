package com.pinnacar.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class CryptoTest {

    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun unpairCommandDetectedAndRoundTrips() {
        val payload = Crypto.newUnpairPayload(from = "Device", deviceId = "dev-1")
        assertTrue(Crypto.isUnpairCommand(payload))
        assertEquals(Crypto.UNPAIR_TEXT, payload.text)
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(
            key,
            enc,
            nowMs = payload.ts,
            alreadySeen = { false }
        )
        assertNotNull(dec)
        assertTrue(Crypto.isUnpairCommand(dec!!))
        assertEquals("dev-1", dec.deviceId)
        assertFalse(Crypto.isUnpairCommand(Crypto.newPayload("geo:1,2", "", "", "dev-1")))
    }

    @Test
    fun revokedCommandDetectedAndRoundTrips() {
        val payload = Crypto.newRevokedPayload(from = "Device", deviceId = "dev-9")
        assertTrue(Crypto.isRevokedCommand(payload))
        assertFalse(Crypto.isUnpairCommand(payload))
        assertEquals(Crypto.REVOKED_TEXT, payload.text)
        assertEquals("pinnacar-cmd-revoked", Crypto.NTFY_REVOKED_TITLE)
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(
            key,
            enc,
            nowMs = payload.ts,
            alreadySeen = { false }
        )
        assertNotNull(dec)
        assertTrue(Crypto.isRevokedCommand(dec!!))
        assertEquals("dev-9", dec.deviceId)
        assertFalse(Crypto.isRevokedCommand(Crypto.newPayload("geo:1,2", "", "", "dev-9")))
    }

    @Test
    fun blockedCommandDetectedAndRoundTrips() {
        val payload = Crypto.newBlockedPayload(from = "Device", deviceId = "dev-8")
        assertTrue(Crypto.isBlockedCommand(payload))
        assertFalse(Crypto.isRevokedCommand(payload))
        assertEquals(Crypto.BLOCKED_TEXT, payload.text)
        assertEquals("pinnacar-cmd-blocked", Crypto.NTFY_BLOCKED_TITLE)
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(
            key,
            enc,
            nowMs = payload.ts,
            alreadySeen = { false }
        )
        assertNotNull(dec)
        assertTrue(Crypto.isBlockedCommand(dec!!))
        assertEquals("dev-8", dec.deviceId)
    }

    @Test
    fun rejectedCommandDetectedAndRoundTrips() {
        val payload = Crypto.newRejectedPayload(from = "Device", deviceId = "dev-7")
        assertTrue(Crypto.isRejectedCommand(payload))
        assertFalse(Crypto.isBlockedCommand(payload))
        assertEquals(Crypto.REJECTED_TEXT, payload.text)
        assertEquals("pinnacar-cmd-rejected", Crypto.NTFY_REJECTED_TITLE)
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(
            key,
            enc,
            nowMs = payload.ts,
            alreadySeen = { false }
        )
        assertNotNull(dec)
        assertTrue(Crypto.isRejectedCommand(dec!!))
        assertEquals("dev-7", dec.deviceId)
    }

    @Test
    fun ackPingPongCommandsRoundTrip() {
        val ack = Crypto.newAckPayload(pinId = "pin-1", from = "HU", deviceId = "dev-1")
        assertTrue(Crypto.isAckCommand(ack))
        assertEquals("pin-1", ack.label)
        assertEquals(Crypto.NTFY_ACK_TITLE, "pinnacar-cmd-ack")

        val ping = Crypto.newPingPayload(from = "Phone", deviceId = "dev-1")
        assertTrue(Crypto.isPingCommand(ping))
        val pong = Crypto.newPongPayload(pingId = ping.id, from = "HU", deviceId = "dev-1")
        assertTrue(Crypto.isPongCommand(pong))
        assertEquals(ping.id, pong.label)

        val enc = Crypto.encrypt(key, pong)
        val dec = Crypto.decryptAndValidate(key, enc, nowMs = pong.ts, alreadySeen = { false })
        assertNotNull(dec)
        assertTrue(Crypto.isPongCommand(dec!!))
        assertEquals(ping.id, dec.label)
    }

    @Test
    fun pairRequestAndPairOkRoundTrip() {
        val req = Crypto.newPairRequestPayload(from = "Phone", deviceId = "dev-2")
        assertTrue(Crypto.isPairRequestCommand(req))
        assertFalse(Crypto.isPairOkCommand(req))
        val ok = Crypto.newPairOkPayload(from = "HU", deviceId = "dev-2")
        assertTrue(Crypto.isPairOkCommand(ok))
        assertEquals(Crypto.NTFY_PAIR_OK_TITLE, "pinnacar-cmd-pair-ok")
        val enc = Crypto.encrypt(key, ok)
        val dec = Crypto.decryptAndValidate(key, enc, nowMs = ok.ts, alreadySeen = { false })
        assertNotNull(dec)
        assertTrue(Crypto.isPairOkCommand(dec!!))
        assertEquals("dev-2", dec.deviceId)
    }

    @Test
    fun roundTripIncludesDeviceId() {
        val payload = Crypto.newPayload(
            text = "https://maps.google.com/?q=1,2",
            label = "Test",
            from = "Sara",
            deviceId = "dev-abc",
            ts = 1_700_000_000_000L
        )
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(
            key,
            enc,
            nowMs = 1_700_000_000_000L,
            alreadySeen = { false }
        )
        assertNotNull(dec)
        assertEquals(payload.id, dec!!.id)
        assertEquals(payload.text, dec.text)
        assertEquals("Test", dec.label)
        assertEquals("Sara", dec.from)
        assertEquals("dev-abc", dec.deviceId)
        assertEquals(Crypto.WIRE_VERSION, dec.v)
    }

    @Test
    fun tamperedCiphertextRejected() {
        val payload = Crypto.newPayload("geo:1,2", "", "", deviceId = "d", ts = 1_700_000_000_000L)
        val enc = Crypto.encrypt(key, payload)
        val bytes = Base64.getDecoder().decode(enc)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
        val bad = Base64.getEncoder().encodeToString(bytes)
        assertNull(Crypto.decryptAndValidate(key, bad, nowMs = 1_700_000_000_000L))
    }

    @Test
    fun replayIdRejected() {
        val payload = Crypto.newPayload("text", "", "", deviceId = "d", ts = 1_700_000_000_000L)
        val enc = Crypto.encrypt(key, payload)
        assertNotNull(
            Crypto.decryptAndValidate(key, enc, nowMs = 1_700_000_000_000L, alreadySeen = { false })
        )
        assertNull(
            Crypto.decryptAndValidate(
                key,
                enc,
                nowMs = 1_700_000_000_000L,
                alreadySeen = { it == payload.id }
            )
        )
    }

    @Test
    fun tooOldRejected() {
        val payload = Crypto.newPayload("text", "", "", deviceId = "d", ts = 1_000_000_000_000L)
        val enc = Crypto.encrypt(key, payload)
        assertNull(
            Crypto.decryptAndValidate(key, enc, nowMs = 1_000_000_000_000L + 3 * 60 * 60 * 1000L)
        )
    }

    @Test
    fun wrongVersionRejected() {
        val bad = PinPayload(
            v = 1,
            id = "x",
            text = "t",
            label = "",
            from = "",
            ts = 1_700_000_000_000L,
            deviceId = "d"
        )
        val enc = Crypto.encrypt(key, bad)
        assertNull(Crypto.decryptAndValidate(key, enc, nowMs = 1_700_000_000_000L))
    }

    @Test
    fun oversizedRejected() {
        val huge = "x".repeat(5000)
        assertNull(Crypto.decryptAndValidate(key, huge, nowMs = System.currentTimeMillis()))
    }

    @Test
    fun pairingPinHashRoundTrip() {
        val hash = Crypto.pairingPinHash("123456", "pc_topic")
        assertTrue(Crypto.verifyPairingPin("123456", "pc_topic", hash))
        assertFalse(Crypto.verifyPairingPin("000000", "pc_topic", hash))
        assertFalse(Crypto.verifyPairingPin("123456", "other", hash))
    }

    @Test
    fun lanSignStableAndVerifies() {
        val body = "cipher-body"
        val ts = 1_700_000_000L
        val sig = Crypto.lanSign(key, body, ts)
        assertTrue(Crypto.lanVerify(key, body, ts, sig, nowSec = ts))
        assertFalse(Crypto.lanVerify(key, body + "x", ts, sig, nowSec = ts))
        assertFalse(Crypto.lanVerify(key, body, ts + 1, sig, nowSec = ts))
        assertFalse(Crypto.lanVerify(key, body, ts, sig, nowSec = ts + Crypto.LAN_MAX_SKEW_SEC + 1))
        assertEquals("abc", Crypto.bearerToken("Bearer abc"))
        assertNull(Crypto.bearerToken("Basic abc"))
    }

    @Test
    fun topicValidation() {
        assertTrue(Crypto.isValidTopic("pc_" + "a".repeat(32)))
        assertFalse(Crypto.isValidTopic("short"))
        assertFalse(Crypto.isValidTopic("bad topic!"))
    }
}
