package com.pinnacar.send

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class PrefsPairingTest {
    private val keyB64 = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
    private val topic = "pc_topic_abcdefghij" // 16+ chars
    private val pin = "a".repeat(64)

    @Test
    fun parseFragmentPairingOk() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh&m=auto&l=https%3A%2F%2F192.168.1.5%3A8787&c=$pin"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals(topic, parsed!!.topic)
        assertEquals(keyB64, parsed.keyBase64)
        assertEquals("https://ntfy.sh", parsed.server)
        assertEquals(DeliveryMode.AUTO, parsed.mode)
        assertEquals("https://192.168.1.5:8787", parsed.localUrl)
        assertEquals(pin, parsed.certPin)
    }

    @Test
    fun parseMissingModeDefaultsAuto() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals(DeliveryMode.AUTO, parsed!!.mode)
    }

    @Test
    fun parseIgnoresLegacyPinHash() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}&ph=deadbeef"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals(topic, parsed!!.topic)
    }

    @Test
    fun rejectBadKeyLength() {
        val shortKey = Base64.getEncoder().encodeToString(ByteArray(16))
        val link = "pinnacar://pair#t=$topic&k=$shortKey"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun rejectShortTopic() {
        val link =
            "pinnacar://pair#t=short&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun rejectWrongHost() {
        assertNull(Prefs.parsePairingLink("pinnacar://other#t=$topic&k=$keyB64"))
    }

    @Test
    fun rejectQueryStringKey() {
        val link =
            "pinnacar://pair?t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}&s=https%3A%2F%2Fntfy.sh"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun dropsNonPrivateLocalUrl() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh&l=http%3A%2F%2Fexample.com%3A8787"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals("", parsed!!.localUrl)
    }

    @Test
    fun dropsHttpsLocalWithoutPin() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=https%3A%2F%2Fntfy.sh&l=https%3A%2F%2F192.168.1.5%3A8787"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals("", parsed!!.localUrl)
    }

    @Test
    fun rejectHttpRelay() {
        val link =
            "pinnacar://pair#t=$topic&k=${java.net.URLEncoder.encode(keyB64, "UTF-8")}" +
                "&s=http%3A%2F%2Fntfy.example"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun normalizeAndroidIdStablePrefix() {
        assertEquals("a_abc123", Prefs.normalizeAndroidId("abc123"))
        assertNull(Prefs.normalizeAndroidId(null))
        assertNull(Prefs.normalizeAndroidId(""))
        assertNull(Prefs.normalizeAndroidId("9774d56d682e549c"))
    }
}
