package com.pinrouter.crypto

data class PinPayload(
    val v: Int,
    val id: String,
    val text: String,
    val label: String,
    val from: String,
    val ts: Long,
    /** Stable sender id; PWA uses [DEVICE_WEB]. */
    val deviceId: String = ""
) {
    companion object {
        const val DEVICE_WEB = "web"
    }
}
