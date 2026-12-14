package com.pinnacar.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeviceStatusTest {
    @Test
    fun wireRoundTrip() {
        assertEquals("pending", DeviceStatus.PENDING.wire)
        assertEquals("allowed", DeviceStatus.ALLOWED.wire)
        assertEquals("blocked", DeviceStatus.BLOCKED.wire)
        assertEquals(DeviceStatus.PENDING, DeviceStatus.fromWire("pending"))
        assertEquals(DeviceStatus.ALLOWED, DeviceStatus.fromWire("ALLOWED"))
        assertEquals(DeviceStatus.BLOCKED, DeviceStatus.fromWire("blocked"))
        assertEquals(DeviceStatus.PENDING, DeviceStatus.fromWire(null))
        assertEquals(DeviceStatus.PENDING, DeviceStatus.fromWire("nope"))
    }
}
