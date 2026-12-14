package com.pinnacar.app

import android.util.Log

/**
 * Debug tracing for allowlist / relay delivery. Never logs coordinates, AES keys, or ciphertext.
 */
internal object PinLog {
    private const val TAG = "Pinnacar"

    fun d(msg: String) {
        Log.d(TAG, msg)
    }

    fun i(msg: String) {
        Log.i(TAG, msg)
    }

    fun w(msg: String) {
        Log.w(TAG, msg)
    }

    fun idPrefix(deviceId: String): String {
        if (deviceId.isBlank()) return "-"
        return if (deviceId.length <= 8) deviceId else deviceId.substring(0, 8)
    }
}
