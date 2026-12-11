package com.pinrouter.send

enum class DeliveryMode(val wire: String) {
    ONLINE("online"),
    LOCAL("local"),
    AUTO("auto");

    companion object {
        fun fromWire(raw: String?): DeliveryMode {
            return entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: ONLINE
        }
    }
}
