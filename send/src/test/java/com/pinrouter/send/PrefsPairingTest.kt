package com.pinrouter.send

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class PrefsPairingTest {

    @Test
    fun parsePairingLink_ok() {
        val key = ByteArray(32) { 7 }
        val b64 = Base64.getEncoder().encodeToString(key)
        val link = "pinrouter://pair?t=pr_testtopic&k=${java.net.URLEncoder.encode(b64, Charsets.UTF_8)}&s=https://ntfy.sh"
        val parsed = Prefs.parsePairingLink(link)
        assertNotNull(parsed)
        assertEquals("pr_testtopic", parsed!!.first)
        assertEquals(b64, parsed.second)
        assertEquals("https://ntfy.sh", parsed.third)
    }

    @Test
    fun parsePairingLink_rejectsBadKeyLength() {
        val shortKey = Base64.getEncoder().encodeToString(ByteArray(16))
        val link = "pinrouter://pair?t=t&k=$shortKey&s=https://ntfy.sh"
        assertNull(Prefs.parsePairingLink(link))
    }

    @Test
    fun parsePairingLink_rejectsWrongHost() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32))
        val link = "pinrouter://other?t=t&k=$key"
        assertNull(Prefs.parsePairingLink(link))
    }
}
