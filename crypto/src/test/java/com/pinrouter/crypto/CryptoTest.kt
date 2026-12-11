package com.pinrouter.crypto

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
        val hash = Crypto.pairingPinHash("123456", "pr_topic")
        assertTrue(Crypto.verifyPairingPin("123456", "pr_topic", hash))
        assertFalse(Crypto.verifyPairingPin("000000", "pr_topic", hash))
        assertFalse(Crypto.verifyPairingPin("123456", "other", hash))
    }
}
