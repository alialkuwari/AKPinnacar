package com.pinnacar.app

/**
 * Thin re-exports so existing `com.pinnacar.app` call sites keep working.
 * Implementation lives in `:crypto` (keep wire format in sync with sender/index.html).
 */
typealias PinPayload = com.pinnacar.crypto.PinPayload

object Crypto {
    const val WIRE_VERSION = com.pinnacar.crypto.Crypto.WIRE_VERSION
    const val MAX_CIPHERTEXT_BYTES = com.pinnacar.crypto.Crypto.MAX_CIPHERTEXT_BYTES

    fun encrypt(key: ByteArray, payload: PinPayload): String =
        com.pinnacar.crypto.Crypto.encrypt(key, payload)

    fun decryptAndValidate(
        key: ByteArray,
        ciphertextB64: String,
        nowMs: Long = System.currentTimeMillis(),
        alreadySeen: (String) -> Boolean = { false }
    ): PinPayload? =
        com.pinnacar.crypto.Crypto.decryptAndValidate(key, ciphertextB64, nowMs, alreadySeen)

    fun newPayload(
        text: String,
        label: String,
        from: String,
        deviceId: String = "",
        ts: Long = System.currentTimeMillis()
    ): PinPayload =
        com.pinnacar.crypto.Crypto.newPayload(text, label, from, deviceId, ts)

    fun pairingPinHash(pin: String, topic: String): String =
        com.pinnacar.crypto.Crypto.pairingPinHash(pin, topic)

    fun verifyPairingPin(pin: String, topic: String, expectedHash: String): Boolean =
        com.pinnacar.crypto.Crypto.verifyPairingPin(pin, topic, expectedHash)
}
