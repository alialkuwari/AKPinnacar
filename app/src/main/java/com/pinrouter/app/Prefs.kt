package com.pinrouter.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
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
        get() = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString(KEY_SERVER, value.trimEnd('/')).apply()

    var senderPageUrl: String
        get() {
            val stored = prefs.getString(KEY_SENDER_URL, null)
            val migrated = migrateSenderPageUrl(stored)
            if (stored != null && stored != migrated) {
                prefs.edit().putString(KEY_SENDER_URL, migrated).apply()
            }
            return migrated
        }
        set(value) = prefs.edit().putString(KEY_SENDER_URL, value.trim()).apply()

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
        get() = DeliveryMode.fromWire(prefs.getString(KEY_DELIVERY_MODE, DeliveryMode.ONLINE.wire))
        set(value) = prefs.edit().putString(KEY_DELIVERY_MODE, value.wire).apply()

    var localPort: Int
        get() = prefs.getInt(KEY_LOCAL_PORT, DEFAULT_LOCAL_PORT).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt(KEY_LOCAL_PORT, value.coerceIn(1024, 65535)).apply()

    fun keyBytes(): ByteArray = Base64.decode(keyBase64, Base64.NO_WRAP)

    /** Creates a new topic + AES key. Returns Pair(topic, keyBase64). */
    fun resetChannel(): Pair<String, String> {
        val newTopic = "pr_" + UUID.randomUUID().toString().replace("-", "")
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val keyB64 = Base64.encodeToString(key, Base64.NO_WRAP)
        prefs.edit()
            .putString(KEY_TOPIC, newTopic)
            .putString(KEY_LAST_MSG, "")
            .putString(KEY_SEEN_IDS, "")
            .putString(KEY_DEVICES, "[]")
            .apply()
        secure.edit().putString(KEY_AES, keyB64).apply()
        prefs.edit().remove(KEY_AES).apply()
        return newTopic to keyB64
    }

    fun newPairingPin(): String {
        val pin = (100_000 + SecureRandom().nextInt(900_000)).toString()
        prefs.edit().putString(KEY_PAIRING_PIN, pin).apply()
        return pin
    }

    fun currentPairingPin(): String {
        val existing = prefs.getString(KEY_PAIRING_PIN, null)
        if (!existing.isNullOrBlank()) return existing
        return newPairingPin()
    }

    fun clearPairingPin() {
        prefs.edit().remove(KEY_PAIRING_PIN).apply()
    }

    fun lanBaseUrl(): String? {
        val ip = ipv4LanAddress() ?: return null
        return "http://$ip:$localPort"
    }

    /**
     * Deep link for Send to Car. Secrets live in the #fragment only.
     * `pinrouter://pair#t=&k=&s=&m=&l=&ph=`
     */
    fun pairingUrl(pin: String = currentPairingPin()): String {
        val local = lanBaseUrl().orEmpty()
        val ph = Crypto.pairingPinHash(pin, topic)
        val fragment = buildString {
            append("t=").append(Uri.encode(topic))
            append("&k=").append(Uri.encode(keyBase64))
            append("&s=").append(Uri.encode(relayServer.trimEnd('/')))
            append("&m=").append(Uri.encode(deliveryMode.wire))
            if (local.isNotBlank()) append("&l=").append(Uri.encode(local))
            append("&ph=").append(Uri.encode(ph))
        }
        return "pinrouter://pair#$fragment"
    }

    /** Web / iOS sender URL + fragment (online only; no PIN required on PWA). */
    fun webPairingUrl(): String {
        val base = senderPageUrl.trim()
        val fragment = "t=${Uri.encode(topic)}&k=${Uri.encode(keyBase64)}&s=${Uri.encode(relayServer.trimEnd('/'))}"
        return if (base.contains('#')) {
            base.substringBefore('#') + "#" + fragment
        } else {
            "$base#$fragment"
        }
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
        val devices = listDevices().toMutableList()
        val idx = devices.indexOfFirst { it.id == id }
        val rec = DeviceRecord(id, label.ifBlank { id }, status)
        if (idx >= 0) devices[idx] = rec else devices.add(rec)
        saveDevices(devices)
    }

    fun revokeDevice(deviceId: String) {
        saveDevices(listDevices().filterNot { it.id == deviceId })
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
        prefs.edit().putString(KEY_DEVICES, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "pinrouter"
        const val SECURE_PREFS_NAME = "pinrouter_secure"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        const val DEFAULT_SENDER_URL = "https://alialkuwari.github.io/AKPinnacar/"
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
        private const val KEY_PAIRING_PIN = "pairing_pin"
        private const val KEY_DEVICES = "devices"
        private const val MAX_SEEN = 200

        fun migrateSenderPageUrl(stored: String?): String {
            val trimmed = stored?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_SENDER_URL
            val host = try {
                java.net.URI(trimmed).host?.lowercase().orEmpty()
            } catch (_: Exception) {
                return DEFAULT_SENDER_URL
            }
            if (host.isEmpty() || host == "example.com" || host.endsWith(".example.com")) {
                return DEFAULT_SENDER_URL
            }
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

        private fun isPrivateIpv4(host: String): Boolean {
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
