package com.pinnacar.send

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarPairingLabelTest {
    @Test
    fun defaultLabelUsesTopicSuffix() {
        val label = Prefs.defaultLabel("pc_abcdefghijklmnop")
        assertTrue(label.startsWith("Car "))
        assertEquals("Car klmnop", label)
    }

    @Test
    fun connectedWindowUsesLastSeen() {
        val now = 1_700_000_000_000L
        val fresh = CarPairing(
            id = "1",
            label = "Car",
            topic = "pc_abcdefghijklmnop",
            server = "https://ntfy.sh",
            mode = DeliveryMode.ONLINE,
            localUrl = "",
            certPin = "",
            deviceId = "d",
            lastSeenMs = now - 1_000L,
            approved = true
        )
        assertEquals(CarLinkStatus.CONNECTED, fresh.shortStatus(now))
        val stale = fresh.copy(lastSeenMs = now - 120_000L)
        assertEquals(CarLinkStatus.PAIRED, stale.shortStatus(now))
        val waiting = fresh.copy(approved = false)
        assertEquals(CarLinkStatus.WAITING_APPROVAL, waiting.shortStatus(now))
    }
}
