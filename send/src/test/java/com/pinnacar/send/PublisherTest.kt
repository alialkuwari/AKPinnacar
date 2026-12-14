package com.pinnacar.send

import com.pinnacar.crypto.Crypto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublisherTest {

    @Test
    fun extractShareText_prefersMapUrlInWhatsAppNoise() {
        val raw = """
            Check this place!
            https://maps.google.com/?q=25.3,51.5
            Sent from WhatsApp
        """.trimIndent()
        assertEquals("https://maps.google.com/?q=25.3,51.5", Publisher.extractShareText(raw))
    }

    @Test
    fun extractShareText_fallsBackToFirstUrl() {
        val raw = "See https://example.com/page and more"
        assertEquals("https://example.com/page", Publisher.extractShareText(raw))
    }

    @Test
    fun extractShareText_plainTextWhenNoUrl() {
        assertEquals("25.3, 51.5", Publisher.extractShareText("25.3, 51.5"))
    }

    @Test
    fun encryptPayload_roundTripsViaSharedCrypto() {
        val key = ByteArray(32) { it.toByte() }
        val payload = Crypto.newPayload(
            text = "https://maps.google.com/?q=1,2",
            label = "Lab",
            from = "Phone",
            deviceId = "dev-test",
            ts = 1_700_000_000_000L
        )
        val enc = Crypto.encrypt(key, payload)
        val dec = Crypto.decryptAndValidate(key, enc, nowMs = 1_700_000_000_000L)
        assertNotNull(dec)
        assertEquals(payload.text, dec!!.text)
        assertEquals("Lab", dec.label)
        assertEquals("Phone", dec.from)
        assertTrue(enc.isNotBlank())
    }

    @Test
    fun lanHttp_allowsPrivateRejectsPublic() {
        assertTrue(LanHttp.isAllowedLocalBase("https://192.168.1.5:8787"))
        assertTrue(LanHttp.isAllowedLocalBase("http://10.0.2.2:8787"))
        assertFalse(LanHttp.isAllowedLocalBase("http://192.168.1.5:8787"))
        assertFalse(LanHttp.isAllowedLocalBase("http://example.com:8787"))
        assertFalse(LanHttp.isAllowedLocalBase("https://example.com:8787"))
        assertTrue(LanHttp.isHttpsRelay("https://ntfy.sh"))
        assertFalse(LanHttp.isHttpsRelay("http://ntfy.sh"))
    }
}
