package com.pinnacar.send

/**
 * One paired car (HU channel). Keys live in EncryptedSharedPreferences as aes_key_<id>.
 * [approved] is false until the car taps Approve for this deviceId.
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
    val lastSeenMs: Long = 0L,
    val approved: Boolean = false
) {
    fun shortStatus(nowMs: Long = System.currentTimeMillis()): CarLinkStatus {
        if (!approved) return CarLinkStatus.WAITING_APPROVAL
        val fresh = lastSeenMs > 0L && nowMs - lastSeenMs <= CONNECTED_WINDOW_MS
        return if (fresh) CarLinkStatus.CONNECTED else CarLinkStatus.PAIRED
    }

    companion object {
        const val CONNECTED_WINDOW_MS = 60_000L
    }
}

enum class CarLinkStatus {
    CONNECTED,
    PAIRED,
    WAITING_APPROVAL
}

data class PairingData(
    val topic: String,
    val keyBase64: String,
    val server: String,
    val mode: DeliveryMode,
    val localUrl: String,
    val certPin: String = ""
)
