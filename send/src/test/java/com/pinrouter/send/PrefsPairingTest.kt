package com.pinrouter.send

import com.pinrouter.crypto.Crypto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class PrefsPairingTest {
    private val keyB64 = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })

    @Test
    fun parseFragmentPairingOk() {
        val ph = Crypto.pairingPinHash("123456", "pr_topic")
        val link =
            "pinrouter://pair#t=pr_topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh&m=auto&l=http%3A%2F%2F192.168.1.5%3A8787&ph=$ph"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals("pr_topic", parsed!!.topic)
        assertEquals(keyB64, parsed.keyBase64)
        assertEquals("https://ntfy.sh", parsed.server)
        assertEquals(DeliveryMode.AUTO, parsed.mode)
        assertEquals("http://192.168.1.5:8787", parsed.localUrl)
        assertTrue(Prefs.verifyPin("123456", parsed))
        assertFalse(Prefs.verifyPin("000000", parsed))
    }

    @Test
    fun rejectMissingPinHash() {
        val link = "pinrouter://pair#t=pr_topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun rejectBadKeyLength() {
        val shortKey = Base64.getEncoder().encodeToString(ByteArray(16))
        val ph = Crypto.pairingPinHash("123456", "t")
        val link = "pinrouter://pair#t=t&k=$shortKey&ph=$ph"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun rejectWrongHost() {
        assertNull(Prefs.parsePairingLink("pinrouter://other#t=a&k=$keyB64&ph=x"))
    }
}
