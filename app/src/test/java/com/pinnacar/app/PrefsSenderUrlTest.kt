package com.pinnacar.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PrefsSenderUrlTest {
    @Test
    fun migrateBlankIsEmpty() {
        assertEquals("", Prefs.migrateSenderPageUrl(null))
        assertEquals("", Prefs.migrateSenderPageUrl("  "))
    }

    @Test
    fun migrateExampleHostCleared() {
        assertEquals("", Prefs.migrateSenderPageUrl("https://example.com/pinnacar/"))
        assertEquals("", Prefs.migrateSenderPageUrl("https://www.example.com/sender"))
    }

    @Test
    fun migrateKeepsCustomHttpsUrl() {
        val custom = "https://pins.myfamily.net/sender/"
        assertEquals(custom, Prefs.migrateSenderPageUrl(custom))
    }

    @Test
    fun migrateDropsGithubPagesDefault() {
        assertEquals("", Prefs.migrateSenderPageUrl("https://alialkuwari.github.io/AKPinnacar/"))
    }

    @Test
    fun migrateRejectsHttp() {
        assertEquals("", Prefs.migrateSenderPageUrl("http://pins.example.org/"))
    }

    @Test
    fun coerceHttpsRelay() {
        assertEquals("https://ntfy.sh", Prefs.coerceHttpsRelay("https://ntfy.sh/"))
        assertNull(Prefs.coerceHttpsRelay("http://ntfy.sh"))
    }
}
