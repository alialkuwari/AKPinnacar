package com.pinnacar.crypto

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wire format v2 (keep in sync with sender/index.html):
 * JSON {v,id,text,label,from,ts,deviceId} → AES-256-GCM → Base64(IV ‖ ciphertext ‖ tag)
 */
object Crypto {
    const val WIRE_VERSION = 2
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128
    const val MAX_CIPHERTEXT_BYTES = 4 * 1024
    private const val MAX_AGE_MS = 2L * 60L * 60L * 1000L

    /**
     * Application control over the normal pin payload (no WIRE_VERSION bump).
     * Client sends this before clearing pairing; HU forgets that deviceId (not denylist).
     */
    const val UNPAIR_TEXT = "pinnacar:cmd:unpair"

    /**
     * HU → client: this deviceId was revoked on the car; clear pairing and re-scan QR.
     */
    const val REVOKED_TEXT = "pinnacar:cmd:revoked"

    /**
     * Non-secret ntfy Title so the client can spot a revoke notice without racing decrypt alone.
     * Must not include device names, topics, or keys.
     */
    const val NTFY_REVOKED_TITLE = "pinnacar-cmd-revoked"

    /**
     * HU → client: this deviceId was blocked on the car; clear pairing (can re-ask after Unblock).
     */
    const val BLOCKED_TEXT = "pinnacar:cmd:blocked"
    const val NTFY_BLOCKED_TITLE = "pinnacar-cmd-blocked"

    /**
     * HU → client: Approve was declined this time; clear pending wait and scan/retry again.
     */
    const val REJECTED_TEXT = "pinnacar:cmd:rejected"
    const val NTFY_REJECTED_TITLE = "pinnacar-cmd-rejected"

    /** HU → client: pin accepted; payload.label = original pin id. */
    const val ACK_TEXT = "pinnacar:cmd:ack"
    const val NTFY_ACK_TITLE = "pinnacar-cmd-ack"

    /** Client → HU connectivity probe. */
    const val PING_TEXT = "pinnacar:cmd:ping"
    const val NTFY_PING_TITLE = "pinnacar-cmd-ping"

    /** HU → client probe reply; payload.label = ping id. */
    const val PONG_TEXT = "pinnacar:cmd:pong"
    const val NTFY_PONG_TITLE = "pinnacar-cmd-pong"

    /**
     * Client → HU after scanning the QR: ask the car to Approve this deviceId
     * before Share is enabled on the phone.
     */
    const val PAIR_REQUEST_TEXT = "pinnacar:cmd:pair"

    /** HU → client after Approve (or when already ALLOWED). */
    const val PAIR_OK_TEXT = "pinnacar:cmd:pair-ok"
    const val NTFY_PAIR_OK_TITLE = "pinnacar-cmd-pair-ok"

    fun isUnpairCommand(payload: PinPayload): Boolean =
        payload.text.trim() == UNPAIR_TEXT

    fun isRevokedCommand(payload: PinPayload): Boolean =
        payload.text.trim() == REVOKED_TEXT

    fun isBlockedCommand(payload: PinPayload): Boolean =
        payload.text.trim() == BLOCKED_TEXT

    fun isRejectedCommand(payload: PinPayload): Boolean =
        payload.text.trim() == REJECTED_TEXT

    fun isAckCommand(payload: PinPayload): Boolean =
        payload.text.trim() == ACK_TEXT

    fun isPingCommand(payload: PinPayload): Boolean =
        payload.text.trim() == PING_TEXT

    fun isPongCommand(payload: PinPayload): Boolean =
        payload.text.trim() == PONG_TEXT

    fun isPairRequestCommand(payload: PinPayload): Boolean =
        payload.text.trim() == PAIR_REQUEST_TEXT

    fun isPairOkCommand(payload: PinPayload): Boolean =
        payload.text.trim() == PAIR_OK_TEXT

    fun encrypt(key: ByteArray, payload: PinPayload): String {
        require(key.size == 32) { "AES-256 key required" }
        val json = JSONObject()
            .put("v", payload.v)
            .put("id", payload.id)
            .put("text", payload.text)
            .put("label", payload.label)
            .put("from", payload.from)
            .put("ts", payload.ts)
            .put("deviceId", payload.deviceId)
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
                ts = obj.optLong("ts", 0L),
                deviceId = obj.optString("deviceId", "")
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
        deviceId: String = "",
        ts: Long = System.currentTimeMillis()
    ): PinPayload =
        PinPayload(
            v = WIRE_VERSION,
            id = UUID.randomUUID().toString(),
            text = text,
            label = label,
            from = from,
            ts = ts,
            deviceId = deviceId
        )

    fun newUnpairPayload(from: String, deviceId: String): PinPayload =
        newPayload(UNPAIR_TEXT, "unpair", from, deviceId)

    fun newRevokedPayload(from: String, deviceId: String): PinPayload =
        newPayload(REVOKED_TEXT, "revoked", from, deviceId)

    fun newBlockedPayload(from: String, deviceId: String): PinPayload =
        newPayload(BLOCKED_TEXT, "blocked", from, deviceId)

    fun newRejectedPayload(from: String, deviceId: String): PinPayload =
        newPayload(REJECTED_TEXT, "rejected", from, deviceId)

    fun newAckPayload(pinId: String, from: String, deviceId: String): PinPayload =
        newPayload(ACK_TEXT, pinId, from, deviceId)

    fun newPingPayload(from: String, deviceId: String): PinPayload =
        newPayload(PING_TEXT, "ping", from, deviceId)

    fun newPongPayload(pingId: String, from: String, deviceId: String): PinPayload =
        newPayload(PONG_TEXT, pingId, from, deviceId)

    fun newPairRequestPayload(from: String, deviceId: String): PinPayload =
        newPayload(PAIR_REQUEST_TEXT, "pair", from, deviceId)

    fun newPairOkPayload(from: String, deviceId: String): PinPayload =
        newPayload(PAIR_OK_TEXT, "pair-ok", from, deviceId)

    /** Pairing PIN hash: hex(SHA-256(pin ‖ "|" ‖ topic)). */
    fun pairingPinHash(pin: String, topic: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val dig = md.digest("$pin|$topic".toByteArray(Charsets.UTF_8))
        return dig.joinToString("") { b -> "%02x".format(b) }
    }

    fun verifyPairingPin(pin: String, topic: String, expectedHash: String): Boolean {
        if (pin.isBlank() || expectedHash.isBlank()) return false
        return pairingPinHash(pin.trim(), topic) == expectedHash.trim().lowercase()
    }

    const val LAN_AUTH_HEADER = "Authorization"
    const val LAN_TS_HEADER = "X-Pinnacar-Ts"
    const val LAN_MAX_SKEW_SEC = 120L

    /** ntfy topic: letters, digits, _- ; length 16–64. */
    fun isValidTopic(topic: String): Boolean =
        topic.length in 16..64 && TOPIC_PATTERN.matches(topic)

    /**
     * Per-request LAN HMAC (transport only; not part of WIRE_VERSION payload).
     * Canonical: POST\n/pin\n{unixSeconds}\n{sha256Hex(bodyUtf8)}
     */
    fun lanSign(key: ByteArray, bodyUtf8: String, unixSeconds: Long = System.currentTimeMillis() / 1000L): String {
        require(key.size == 32) { "AES-256 key required" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val sig = mac.doFinal(lanCanonical(bodyUtf8, unixSeconds).toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sig)
    }

    fun lanVerify(
        key: ByteArray,
        bodyUtf8: String,
        unixSeconds: Long,
        signatureB64: String,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        if (key.size != 32) return false
        if (kotlin.math.abs(nowSec - unixSeconds) > LAN_MAX_SKEW_SEC) return false
        val expected = try {
            lanSign(key, bodyUtf8, unixSeconds)
        } catch (_: Exception) {
            return false
        }
        return constantTimeEquals(expected, signatureB64.trim())
    }

    fun bearerToken(authorizationHeader: String?): String? {
        val raw = authorizationHeader?.trim().orEmpty()
        if (!raw.startsWith("Bearer ", ignoreCase = true)) return null
        return raw.substring(7).trim().ifBlank { null }
    }

    private fun lanCanonical(bodyUtf8: String, unixSeconds: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(bodyUtf8.toByteArray(Charsets.UTF_8))
            .joinToString("") { b -> "%02x".format(b) }
        return "POST\n/pin\n$unixSeconds\n$digest"
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val aa = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        if (aa.size != bb.size) return false
        var diff = 0
        for (i in aa.indices) diff = diff or (aa[i].toInt() xor bb[i].toInt())
        return diff == 0
    }

    private val TOPIC_PATTERN = Regex("^[A-Za-z0-9_-]+$")
}
