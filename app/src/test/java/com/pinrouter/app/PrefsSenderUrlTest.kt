package com.pinrouter.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PrefsSenderUrlTest {
    @Test
    fun migrateBlankUsesDefault() {
        assertEquals(Prefs.DEFAULT_SENDER_URL, Prefs.migrateSenderPageUrl(null))
        assertEquals(Prefs.DEFAULT_SENDER_URL, Prefs.migrateSenderPageUrl("  "))
    }

    @Test
    fun migrateExampleHostUsesDefault() {
        assertEquals(
            Prefs.DEFAULT_SENDER_URL,
            Prefs.migrateSenderPageUrl("https://example.com/pinrouter/")
        )
        assertEquals(
            Prefs.DEFAULT_SENDER_URL,
            Prefs.migrateSenderPageUrl("https://www.example.com/sender")
        )
    }

    @Test
    fun migrateKeepsCustomHttpsUrl() {
        val custom = "https://pins.myfamily.net/sender/"
        assertEquals(custom, Prefs.migrateSenderPageUrl(custom))
    }

    @Test
    fun migrateKeepsPagesDefault() {
        assertEquals(
            Prefs.DEFAULT_SENDER_URL,
            Prefs.migrateSenderPageUrl(Prefs.DEFAULT_SENDER_URL)
        )
    }
}
