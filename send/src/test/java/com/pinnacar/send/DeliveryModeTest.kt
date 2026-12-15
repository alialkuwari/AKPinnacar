package com.pinnacar.send

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeliveryModeTest {
    @Test
    fun fromWireDefaultsToAuto() {
        assertEquals(DeliveryMode.AUTO, DeliveryMode.fromWire(null))
        assertEquals(DeliveryMode.AUTO, DeliveryMode.fromWire(""))
        assertEquals(DeliveryMode.AUTO, DeliveryMode.fromWire("nope"))
    }

    @Test
    fun fromWireParsesKnown() {
        assertEquals(DeliveryMode.ONLINE, DeliveryMode.fromWire("online"))
        assertEquals(DeliveryMode.LOCAL, DeliveryMode.fromWire("LOCAL"))
        assertEquals(DeliveryMode.AUTO, DeliveryMode.fromWire("auto"))
    }
}
