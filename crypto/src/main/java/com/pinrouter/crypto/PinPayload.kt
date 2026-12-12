package com.pinrouter.crypto

data class PinPayload(
    val v: Int,
    val id: String,
    val text: String,
    val label: String,
    val from: String,
    val ts: Long,
    /**
     * Stable sender id. Android Send uses a UUID; PWA uses `web_<uuid>` per browser.
     * Blank ids are treated as [DEVICE_WEB] on the HU for legacy messages.
     */
    val deviceId: String = ""
) {
    companion object {
        const val DEVICE_WEB = "web"
    }
}
