package com.pinrouter.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinkExpanderTest {

    @Test
    fun needsExpansion_gooGlShortLink() {
        assertTrue(LinkExpander.needsExpansion("https://maps.app.goo.gl/abc123"))
    }

    @Test
    fun needsExpansion_plainCoordinates_false() {
        assertFalse(LinkExpander.needsExpansion("25.3, 51.5"))
    }

    @Test
    fun needsExpansion_unknownHost_false() {
        assertFalse(LinkExpander.needsExpansion("https://example.com/maps?q=1,2"))
    }

    @Test
    fun isAllowedHost_suffixAndSubdomain() {
        assertTrue(LinkExpander.isAllowedHost("maps.app.goo.gl"))
        assertTrue(LinkExpander.isAllowedHost("www.waze.com"))
        assertFalse(LinkExpander.isAllowedHost("evil-goo.gl.attacker.com"))
        assertFalse(LinkExpander.isAllowedHost("example.com"))
    }

    @Test
    fun extractHttpUrl_picksFirstUrl() {
        val url = LinkExpander.extractHttpUrl("See https://maps.google.com/?q=1,2 please")
        assertEquals("https://maps.google.com/?q=1,2", url)
    }

    @Test
    fun extractHttpUrl_none() {
        assertNull(LinkExpander.extractHttpUrl("no link here"))
    }

    @Test
    fun expandAndParse_directCoords_noNetwork() {
        val pin = LinkExpander.expandAndParse("25.2867, 51.5340", "Doha")
        assertTrue(pin.hasCoordinates)
        assertNotNull(pin.lat)
        assertNotNull(pin.lon)
    }
}
