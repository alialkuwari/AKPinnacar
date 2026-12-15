package com.pinnacar.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import com.pinnacar.crypto.PinPayload
import org.json.JSONArray
import org.json.JSONObject
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.UUID

class Prefs(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secure: SharedPreferences = SecurePrefs.open(appContext, SECURE_PREFS_NAME)

    init {
        SecurePrefs.migrateKey(prefs, secure, KEY_AES)
    }

    var topic: String
        get() = prefs.getString(KEY_TOPIC, null) ?: resetChannel().first
        set(value) = prefs.edit().putString(KEY_TOPIC, value).apply()

    var keyBase64: String
        get() {
            val existing = secure.getString(KEY_AES, null)
            if (existing != null) return existing
            return resetChannel().second
        }
        set(value) = secure.edit().putString(KEY_AES, value).apply()

    var relayServer: String
        get() {
            val raw = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
            return coerceHttpsRelay(raw) ?: DEFAULT_SERVER
        }
        set(value) {
            val coerced = coerceHttpsRelay(value) ?: return
            prefs.edit().putString(KEY_SERVER, coerced).apply()
        }

    /** Optional override for web sender; blank means use HU local HTTPS. */
    var senderPageUrl: String
        get() {
            val stored = prefs.getString(KEY_SENDER_URL, null)
            val migrated = migrateSenderPageUrl(stored)
            if (stored != null && stored != migrated) {
                prefs.edit().putString(KEY_SENDER_URL, migrated).apply()
            }
            return migrated
        }
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) {
                prefs.edit().putString(KEY_SENDER_URL, "").apply()
                return
            }
            val ok = migrateSenderPageUrl(trimmed)
            prefs.edit().putString(KEY_SENDER_URL, ok).apply()
        }

    var leafCertPin: String
        get() = prefs.getString(KEY_LEAF_PIN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LEAF_PIN, value.trim().lowercase()).apply()

    var mapsPreviewMode: Boolean
        get() = prefs.getBoolean(KEY_MAPS_PREVIEW, false)
        set(value) = prefs.edit().putBoolean(KEY_MAPS_PREVIEW, value).apply()

    /** "system" | "en" | "ar" */
    var appLanguage: String
        get() = prefs.getString(KEY_LANG, LocaleHelper.SYSTEM) ?: LocaleHelper.SYSTEM
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    var radarbotPackage: String
        get() {
            val stored = prefs.getString(KEY_RADARBOT_PKG, null)
            return if (stored.isNullOrBlank()) Targets.PKG_RADARBOT else stored
        }
        set(value) {
            val allowed = Targets.RADARBOT_PACKAGE_CANDIDATES
            val v = value.trim()
            prefs.edit().putString(
                KEY_RADARBOT_PKG,
                if (v in allowed) v else Targets.PKG_RADARBOT
            ).apply()
        }

    var lastMessageId: String
        get() = prefs.getString(KEY_LAST_MSG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_MSG, value).apply()

    var deliveryMode: DeliveryMode
        get() = DeliveryMode.fromWire(prefs.getString(KEY_DELIVERY_MODE, DeliveryMode.AUTO.wire))
        set(value) = prefs.edit().putString(KEY_DELIVERY_MODE, value.wire).apply()

    var localPort: Int
        get() = prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt(KEY_LOCAL_PORT, value.coerceIn(1024, 65535)).apply()

    fun keyBytes(): ByteArray = Base64.decode(keyBase64, Base64.NO_WRAP)

    /**
     * New topic + AES key; clears paired/pending devices, revoke denylist, and replay history.
     * Keeps BLOCKED devices (only [resetApp] clears the block list) and other settings.
     */
    fun resetChannel(): Pair<String, String> {
        val blockedOnly = listDevices().filter { it.status == DeviceStatus.BLOCKED }
        val newTopic = "pc_" + UUID.randomUUID().toString().replace("-", "")
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val keyB64 = Base64.encodeToString(key, Base64.NO_WRAP)
        // commit(): RelayService must read the new topic/key immediately after reload.
        prefs.edit()
            .putString(KEY_TOPIC, newTopic)
            .putString(KEY_LAST_MSG, "")
            .putString(KEY_SEEN_IDS, "")
            .putString(KEY_REVOKED_IDS, "[]")
            .putString(KEY_LEAF_PIN, "")
            .commit()
        saveDevices(blockedOnly)
        secure.edit().putString(KEY_AES, keyB64).commit()
        prefs.edit().remove(KEY_AES).commit()
        LanCertFactory.clear(appContext)
        return newTopic to keyB64
    }

    /** Factory wipe: all prefs cleared, then a fresh channel. */
    fun resetApp(): Pair<String, String> {
        LanCertFactory.clear(appContext)
        prefs.edit().clear().apply()
        secure.edit().clear().apply()
        return resetChannel()
    }

    fun lanBaseUrl(): String? {
        val ip = LanBind.resolve(appContext)?.ipv4 ?: ipv4LanAddress() ?: return null
        return "https://$ip:$localPort"
    }

    /**
     * Deep link for Pinnacar Client. Secrets live in the #fragment only.
     * `pinnacar://pair#t=&k=&s=&m=&l=&c=`
     */
    fun pairingUrl(): String {
        val local = lanBaseUrl().orEmpty()
        val pin = leafCertPin
        val fragment = buildString {
            append("t=").append(Uri.encode(topic))
            append("&k=").append(Uri.encode(keyBase64))
            append("&s=").append(Uri.encode(relayServer.trimEnd('/')))
            append("&m=").append(Uri.encode(deliveryMode.wire))
            if (local.isNotBlank()) append("&l=").append(Uri.encode(local))
            if (pin.isNotBlank()) append("&c=").append(Uri.encode(pin))
        }
        return "pinnacar://pair#$fragment"
    }

    /**
     * Web sender: HU local HTTPS when available, else optional custom HTTPS override.
     * Returns null when neither is usable (caller should hide web QR).
     */
    fun webPairingUrl(): String? {
        val override = senderPageUrl.trim()
        val base = when {
            override.isNotBlank() && migrateSenderPageUrl(override).isNotBlank() ->
                migrateSenderPageUrl(override).trimEnd('/')
            else -> lanBaseUrl()?.trimEnd('/')
        } ?: return null
        if (!base.startsWith("https://", ignoreCase = true)) return null
        val pin = leafCertPin
        val fragment = buildString {
            append("t=").append(Uri.encode(topic))
            append("&k=").append(Uri.encode(keyBase64))
            append("&s=").append(Uri.encode(relayServer.trimEnd('/')))
            if (pin.isNotBlank()) append("&c=").append(Uri.encode(pin))
        }
        return "$base#$fragment"
    }

    fun hasSeenId(id: String): Boolean {
        val seen = prefs.getString(KEY_SEEN_IDS, "") ?: ""
        return seen.split(',').any { it == id }
    }

    fun markSeenId(id: String) {
        val existing = (prefs.getString(KEY_SEEN_IDS, "") ?: "")
            .split(',')
            .filter { it.isNotBlank() }
            .toMutableList()
        existing.removeAll { it == id }
        existing.add(id)
        while (existing.size > MAX_SEEN) {
            existing.removeAt(0)
        }
        prefs.edit().putString(KEY_SEEN_IDS, existing.joinToString(",")).apply()
    }

    fun listDevices(): List<DeviceRecord> {
        val raw = prefs.getString(KEY_DEVICES, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        DeviceRecord(
                            id = o.getString("id"),
                            label = o.optString("label", ""),
                            status = DeviceStatus.fromWire(o.optString("status", "pending"))
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun deviceStatus(deviceId: String): DeviceStatus? {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        return listDevices().firstOrNull { it.id == id }?.status
    }

    fun upsertDevice(deviceId: String, label: String, status: DeviceStatus) {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        if (isRevoked(id)) {
            PinLog.i("prefs upsert ignored (revoked) device=${PinLog.idPrefix(id)}")
            return
        }
        val devices = listDevices().toMutableList()
        val idx = devices.indexOfFirst { it.id == id }
        val rec = DeviceRecord(id, label.ifBlank { id }, status)
        if (idx >= 0) devices[idx] = rec else devices.add(rec)
        saveDevices(devices)
        PinLog.d("prefs upsert device=${PinLog.idPrefix(id)} status=${status.wire} count=${devices.size}")
    }

    /** Client unpair / allowlist cleanup — does not denylist. */
    fun forgetDevice(deviceId: String) {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        val before = listDevices().size
        saveDevices(listDevices().filterNot { it.id == id })
        PinLog.i("prefs forget device=${PinLog.idPrefix(id)} before=$before after=${listDevices().size}")
    }

    /** Drop every BLOCKED entry only — paired/pending and revoke denylist stay. */
    fun clearBlockedDevices() {
        val before = listDevices()
        val kept = before.filter { it.status != DeviceStatus.BLOCKED }
        saveDevices(kept)
        PinLog.i("prefs clearBlocked removed=${before.size - kept.size} kept=${kept.size}")
    }

    /** Settings Revoke: forget + permanent denylist until Reset or new deviceId. */
    fun revokeDevice(deviceId: String) {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        forgetDevice(id)
        addRevokedId(id)
        PinLog.i("prefs revoke+denylist device=${PinLog.idPrefix(id)}")
    }

    fun isRevoked(deviceId: String): Boolean {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        return listRevokedIds().contains(id)
    }

    fun listRevokedIds(): Set<String> =
        parseRevokedIds(prefs.getString(KEY_REVOKED_IDS, "[]"))

    private fun addRevokedId(deviceId: String) {
        val id = deviceId.ifBlank { PinPayload.DEVICE_WEB }
        if (id.isBlank()) return
        val next = listRevokedIds().toMutableSet()
        next.add(id)
        prefs.edit().putString(KEY_REVOKED_IDS, encodeRevokedIds(next)).commit()
    }

    private fun saveDevices(devices: List<DeviceRecord>) {
        val arr = JSONArray()
        devices.forEach { d ->
            arr.put(
                JSONObject()
                    .put("id", d.id)
                    .put("label", d.label)
                    .put("status", d.status.wire)
            )
        }
        // commit(): Approve/Block/Revoke must be visible to the next ingestCiphertext.
        prefs.edit().putString(KEY_DEVICES, arr.toString()).commit()
    }

    companion object {
        const val PREFS_NAME = "pinnacar"
        const val SECURE_PREFS_NAME = "pinnacar_secure"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        /** Empty: use HU-hosted HTTPS sender (no public Pages default). */
        const val DEFAULT_SENDER_URL = ""
        const val DEFAULT_LOCAL_PORT = 8787
        private const val KEY_TOPIC = "topic"
        private const val KEY_AES = "aes_key"
        private const val KEY_SERVER = "relay_server"
        private const val KEY_SENDER_URL = "sender_url"
        private const val KEY_MAPS_PREVIEW = "maps_preview"
        private const val KEY_RADARBOT_PKG = "radarbot_pkg"
        private const val KEY_LAST_MSG = "last_msg_id"
        private const val KEY_SEEN_IDS = "seen_ids"
        private const val KEY_DELIVERY_MODE = "delivery_mode"
        private const val KEY_LOCAL_PORT = "local_port"
        private const val KEY_DEVICES = "devices"
        private const val KEY_REVOKED_IDS = "revoked_ids"
        private const val KEY_LEAF_PIN = "lan_leaf_pin"
        private const val MAX_SEEN = 200

        fun parseRevokedIds(raw: String?): Set<String> {
            return try {
                val arr = JSONArray(raw ?: "[]")
                buildSet {
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i, "").trim()
                        if (id.isNotEmpty()) add(id)
                    }
                }
            } catch (_: Exception) {
                emptySet()
            }
        }

        fun encodeRevokedIds(ids: Set<String>): String {
            val arr = JSONArray()
            ids.sorted().forEach { arr.put(it) }
            return arr.toString()
        }

        fun coerceHttpsRelay(raw: String?): String? {
            val trimmed = raw?.trim()?.trimEnd('/').orEmpty()
            if (trimmed.isEmpty()) return null
            return try {
                val u = java.net.URI(trimmed)
                if (!u.scheme.equals("https", ignoreCase = true)) return null
                if (u.host.isNullOrBlank()) return null
                trimmed
            } catch (_: Exception) {
                null
            }
        }

        fun migrateSenderPageUrl(stored: String?): String {
            val trimmed = stored?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val host = try {
                java.net.URI(trimmed).host?.lowercase().orEmpty()
            } catch (_: Exception) {
                return ""
            }
            if (host.isEmpty() || host == "example.com" || host.endsWith(".example.com")) {
                return ""
            }
            // Drop former public GitHub Pages default when keeping the project private.
            if (host == "alialkuwari.github.io") return ""
            if (!trimmed.startsWith("https://", ignoreCase = true)) return ""
            return trimmed
        }

        fun ipv4LanAddress(): String? {
            return try {
                NetworkInterface.getNetworkInterfaces()?.toList()
                    ?.flatMap { it.inetAddresses.toList() }
                    ?.mapNotNull { addr ->
                        if (addr.isLoopbackAddress) return@mapNotNull null
                        val host = addr.hostAddress ?: return@mapNotNull null
                        if (host.contains(':')) return@mapNotNull null // IPv6
                        if (isPrivateIpv4(host)) host else null
                    }
                    ?.firstOrNull()
            } catch (_: Exception) {
                null
            }
        }

        fun isPrivateIpv4(host: String): Boolean {
            val p = host.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return false
            if (p[0] == 10) return true
            if (p[0] == 172 && p[1] in 16..31) return true
            if (p[0] == 192 && p[1] == 168) return true
            if (p[0] == 169 && p[1] == 254) return true
            return false
        }
    }
}

enum class DeviceStatus(val wire: String) {
    PENDING("pending"),
    ALLOWED("allowed"),
    BLOCKED("blocked");

    companion object {
        fun fromWire(raw: String?): DeviceStatus =
            entries.firstOrNull { it.wire.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

data class DeviceRecord(
    val id: String,
    val label: String,
    val status: DeviceStatus
)
