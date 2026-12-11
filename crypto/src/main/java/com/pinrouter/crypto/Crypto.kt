package com.pinrouter.crypto

import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wire format v1 (keep in sync with sender/index.html):
 * JSON {v,id,text,label,from,ts} → AES-256-GCM → Base64(IV ‖ ciphertext ‖ tag)
 */
object Crypto {
    const val WIRE_VERSION = 1
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128
    private const val MAX_CIPHERTEXT_BYTES = 4 * 1024
    private const val MAX_AGE_MS = 2L * 60L * 60L * 1000L

    fun encrypt(key: ByteArray, payload: PinPayload): String {
        require(key.size == 32) { "AES-256 key required" }
        val json = JSONObject()
            .put("v", payload.v)
            .put("id", payload.id)
            .put("text", payload.text)
            .put("label", payload.label)
            .put("from", payload.from)
            .put("ts", payload.ts)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val iv = ByteArray(GCM_IV_LENGTH).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(json)
        val combined = ByteBuffer.allocate(iv.size + encrypted.size).put(iv).put(encrypted).array()
        return Base64.getEncoder().encodeToString(combined)
    }

    /**
     * Decrypts base64(iv || ciphertext||tag). Returns null if decrypt fails or payload is rejected.
     */
    fun decryptAndValidate(
        key: ByteArray,
        ciphertextB64: String,
        nowMs: Long = System.currentTimeMillis(),
        alreadySeen: (String) -> Boolean = { false }
    ): PinPayload? {
        if (key.size != 32) return null
        val combined = try {
            Base64.getDecoder().decode(ciphertextB64.replace("\n", "").replace("\r", ""))
        } catch (_: Exception) {
            return null
        }
        if (combined.size > MAX_CIPHERTEXT_BYTES) return null
        if (combined.size <= GCM_IV_LENGTH) return null

        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(cipherBytes)
        } catch (_: Exception) {
            return null
        }

        val payload = try {
            val obj = JSONObject(String(plain, Charsets.UTF_8))
            PinPayload(
                v = obj.optInt("v", 0),
                id = obj.optString("id", ""),
                text = obj.optString("text", ""),
                label = obj.optString("label", ""),
                from = obj.optString("from", ""),
                ts = obj.optLong("ts", 0L)
            )
        } catch (_: Exception) {
            return null
        }

        if (payload.v != WIRE_VERSION) return null
        if (payload.id.isBlank()) return null
        if (alreadySeen(payload.id)) return null
        if (payload.ts <= 0L) return null
        val age = nowMs - payload.ts
        if (age > MAX_AGE_MS || age < -60_000L) return null
        if (payload.text.isBlank()) return null
        return payload
    }

    fun newPayload(
        text: String,
        label: String,
        from: String,
        ts: Long = System.currentTimeMillis()
    ): PinPayload =
        PinPayload(
            v = WIRE_VERSION,
            id = UUID.randomUUID().toString(),
            text = text,
            label = label,
            from = from,
            ts = ts
        )
}
