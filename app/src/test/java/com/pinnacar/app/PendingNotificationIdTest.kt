package com.pinnacar.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class PendingNotificationIdTest {
    @Test
    fun pendingPairRetriesShareOneIdPerDevice() {
        val device = "a_phone_abc123"
        val first = RelayService.pinNotificationId(DeviceStatus.PENDING, "id-1", device)
        val second = RelayService.pinNotificationId(DeviceStatus.PENDING, "id-2", device)
        assertEquals(first, second)
    }

    @Test
    fun pendingIdsDifferAcrossDevices() {
        val a = RelayService.pinNotificationId(DeviceStatus.PENDING, "id-1", "device_a")
        val b = RelayService.pinNotificationId(DeviceStatus.PENDING, "id-1", "device_b")
        assertNotEquals(a, b)
    }

    @Test
    fun allowedPinsKeepPerMessageIds() {
        val device = "a_phone_abc123"
        val first = RelayService.pinNotificationId(DeviceStatus.ALLOWED, "pin-1", device)
        val second = RelayService.pinNotificationId(DeviceStatus.ALLOWED, "pin-2", device)
        assertNotEquals(first, second)
    }
}
