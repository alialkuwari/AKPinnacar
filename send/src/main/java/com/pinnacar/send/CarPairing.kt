package com.pinnacar.send

/**
 * One paired car (HU channel). Keys live in EncryptedSharedPreferences as aes_key_<id>.
 */
data class CarPairing(
    val id: String,
    val label: String,
    val topic: String,
    val server: String,
    val mode: DeliveryMode,
    val localUrl: String,
    val certPin: String,
    val deviceId: String,
    val lastSeenMs: Long = 0L
) {
    fun shortStatus(nowMs: Long = System.currentTimeMillis()): CarLinkStatus {
        val fresh = lastSeenMs > 0L && nowMs - lastSeenMs <= CONNECTED_WINDOW_MS
        return if (fresh) CarLinkStatus.CONNECTED else CarLinkStatus.PAIRED
    }

    companion object {
        const val CONNECTED_WINDOW_MS = 60_000L
    }
}

enum class CarLinkStatus {
    CONNECTED,
    PAIRED
}

data class PairingData(
    val topic: String,
    val keyBase64: String,
    val server: String,
    val mode: DeliveryMode,
    val localUrl: String,
    val certPin: String = ""
)
