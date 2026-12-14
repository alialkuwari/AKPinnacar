package com.pinnacar.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrefsRevokedIdsTest {

    @Test
    fun parseAndEncodeRoundTrip() {
        val raw = Prefs.encodeRevokedIds(setOf("b", "a", "a"))
        val parsed = Prefs.parseRevokedIds(raw)
        assertEquals(setOf("a", "b"), parsed)
    }

    @Test
    fun parseEmptyAndGarbage() {
        assertTrue(Prefs.parseRevokedIds(null).isEmpty())
        assertTrue(Prefs.parseRevokedIds("[]").isEmpty())
        assertTrue(Prefs.parseRevokedIds("not-json").isEmpty())
        assertTrue(Prefs.parseRevokedIds("""["","  ","x"]""").contains("x"))
        assertFalse(Prefs.parseRevokedIds("""["x"]""").contains("y"))
    }
}
