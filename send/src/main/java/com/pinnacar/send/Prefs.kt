package com.pinnacar.send

import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Prefs(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secure = SecurePrefs.open(appContext, SECURE_PREFS_NAME)

    init {
        SecurePrefs.migrateKey(prefs, secure, KEY_AES)
        migrateLegacySinglePairing()
    }

    /** True when at least one car has been Approved on the HU. */
    val isPaired: Boolean
        get() = listPairings().any { it.approved }

    fun listApprovedPairings(): List<CarPairing> =
        listPairings().filter { it.approved }

    /** Display name shown on cars; defaults to Bluetooth / system device name. */
    var fromName: String
        get() {
            val stored = prefs.getString(KEY_FROM, null)?.trim().orEmpty()
            if (stored.isNotEmpty()) return stored
            val derived = DeviceName.resolve(appContext)
            prefs.edit().putString(KEY_FROM, derived).apply()
            return derived
        }
        set(value) = prefs.edit().putString(KEY_FROM, value.trim()).apply()

    var appLanguage: String
        get() = prefs.getString(KEY_LANG, LocaleHelper.SYSTEM) ?: LocaleHelper.SYSTEM
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    /** Progressive tip after first pair until the first successful share. */
    var showPairedNextSteps: Boolean
        get() = prefs.getBoolean(KEY_PAIR_NEXT_STEPS, false)
        set(value) = prefs.edit().putBoolean(KEY_PAIR_NEXT_STEPS, value).apply()

    fun listPairings(): List<CarPairing> {
        val raw = prefs.getString(KEY_PAIRINGS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.getString("id")
                    // Legacy pairings (no approved field) stay usable.
                    val approved = if (o.has("approved")) o.optBoolean("approved", false) else true
                    add(
                        CarPairing(
                            id = id,
                            label = o.optString("label", defaultLabel(o.getString("topic"))),
                            topic = o.getString("topic"),
                            server = o.optString("server", DEFAULT_SERVER),
                            mode = DeliveryMode.fromWire(o.optString("mode", DeliveryMode.AUTO.wire)),
                            localUrl = o.optString("localUrl", ""),
                            certPin = o.optString("certPin", ""),
                            deviceId = o.optString("deviceId", ""),
                            lastSeenMs = o.optLong("lastSeenMs", 0L),
                            approved = approved
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun pairing(id: String): CarPairing? =
        listPairings().firstOrNull { it.id == id }

    fun keyBytes(pairing: CarPairing): ByteArray? {
        val b64 = secure.getString(secureKeyName(pairing.id), null) ?: return null
        return try {
            Base64.decode(b64, Base64.DEFAULT).takeIf { it.size == 32 }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Stable phone identity for HU allow/block — survives clear-data / reinstall
     * (ANDROID_ID). Random UUIDs would let a blocked phone reappear as a new device.
     */
    fun phoneDeviceId(): String {
        val androidId = try {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        } catch (_: Exception) {
            null
        }
        val fromOs = normalizeAndroidId(androidId)
        if (fromOs != null) return fromOs
        var stored = prefs.getString(KEY_STABLE_DEVICE, null)?.trim().orEmpty()
        if (stored.isBlank()) {
            stored = "u_" + UUID.randomUUID().toString()
            prefs.edit().putString(KEY_STABLE_DEVICE, stored).apply()
        }
        return stored
    }

    /**
     * Upsert by topic: re-scan updates that car; new topic adds a car.
     * Always uses [phoneDeviceId] so Block on the HU sticks across reinstall.
     */
    fun upsertPairing(data: PairingData): CarPairing {
        val cars = listPairings().toMutableList()
        val existing = cars.indexOfFirst { it.topic == data.topic }
        val id: String
        val deviceId = phoneDeviceId()
        val label: String
        val lastSeen: Long
        // Re-scan always re-requests HU Approve (accidental QR).
        if (existing >= 0) {
            val prev = cars[existing]
            id = prev.id
            label = prev.label
            lastSeen = prev.lastSeenMs
        } else {
            id = UUID.randomUUID().toString()
            label = defaultLabel(data.topic)
            lastSeen = 0L
        }
        val car = CarPairing(
            id = id,
            label = label,
            topic = data.topic,
            server = data.server.trimEnd('/').ifBlank { DEFAULT_SERVER },
            mode = data.mode,
            localUrl = data.localUrl.trim().trimEnd('/'),
            certPin = data.certPin.trim().lowercase(),
            deviceId = deviceId,
            lastSeenMs = lastSeen,
            approved = false
        )
        if (existing >= 0) cars[existing] = car else cars.add(car)
        savePairingsMeta(cars)
        secure.edit().putString(secureKeyName(id), data.keyBase64).apply()
        return car
    }

    fun renamePairing(id: String, label: String) {
        val cars = listPairings().toMutableList()
        val idx = cars.indexOfFirst { it.id == id }
        if (idx < 0) return
        cars[idx] = cars[idx].copy(label = label.trim().ifBlank { cars[idx].label })
        savePairingsMeta(cars)
    }

    fun touchLastSeen(id: String, whenMs: Long = System.currentTimeMillis()) {
        val cars = listPairings().toMutableList()
        val idx = cars.indexOfFirst { it.id == id }
        if (idx < 0) return
        cars[idx] = cars[idx].copy(lastSeenMs = whenMs)
        savePairingsMeta(cars)
    }

    fun markApproved(id: String) {
        val cars = listPairings().toMutableList()
        val idx = cars.indexOfFirst { it.id == id }
        if (idx < 0) return
        cars[idx] = cars[idx].copy(approved = true, lastSeenMs = System.currentTimeMillis())
        savePairingsMeta(cars)
    }

    /** Switch link mode for one car (e.g. Local failed → Online). */
    fun setPairingMode(id: String, mode: DeliveryMode) {
        val cars = listPairings().toMutableList()
        val idx = cars.indexOfFirst { it.id == id }
        if (idx < 0) return
        cars[idx] = cars[idx].copy(mode = mode)
        savePairingsMeta(cars)
    }

    fun removePairing(id: String) {
        val cars = listPairings().filterNot { it.id == id }
        savePairingsMeta(cars)
        secure.edit().remove(secureKeyName(id)).apply()
        if (cars.isEmpty()) {
            prefs.edit().putBoolean(KEY_PAIR_NEXT_STEPS, false).putString(KEY_QUEUE, "[]").apply()
        }
    }

    fun clearAllPairings() {
        listPairings().forEach { secure.edit().remove(secureKeyName(it.id)).apply() }
        prefs.edit()
            .putString(KEY_PAIRINGS, "[]")
            .putString(KEY_QUEUE, "[]")
            .putBoolean(KEY_PAIR_NEXT_STEPS, false)
            .apply()
        // Legacy single-key leftovers
        secure.edit().remove(KEY_AES).apply()
        prefs.edit()
            .remove(KEY_TOPIC)
            .remove(KEY_LOCAL_URL)
            .remove(KEY_CERT_PIN)
            .remove(KEY_DEVICE_ID)
            .apply()
    }

    fun loadQueue(): List<QueuedPin> {
        val raw = prefs.getString(KEY_QUEUE, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        QueuedPin(
                            text = o.getString("text"),
                            label = o.optString("label", ""),
                            ts = o.getLong("ts"),
                            pairingId = o.optString("pairingId", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveQueue(items: List<QueuedPin>) {
        val now = System.currentTimeMillis()
        val pruned = items.filter { now - it.ts < QUEUE_MAX_AGE_MS }
        val arr = JSONArray()
        pruned.forEach { q ->
            arr.put(
                JSONObject()
                    .put("text", q.text)
                    .put("label", q.label)
                    .put("ts", q.ts)
                    .put("pairingId", q.pairingId)
            )
        }
        prefs.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }

    fun enqueue(text: String, label: String, pairingId: String = "") {
        val q = loadQueue().toMutableList()
        q.add(QueuedPin(text, label, System.currentTimeMillis(), pairingId))
        saveQueue(q)
    }

    private fun savePairingsMeta(cars: List<CarPairing>) {
        val arr = JSONArray()
        cars.forEach { c ->
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("label", c.label)
                    .put("topic", c.topic)
                    .put("server", c.server)
                    .put("mode", c.mode.wire)
                    .put("localUrl", c.localUrl)
                    .put("certPin", c.certPin)
                    .put("deviceId", c.deviceId)
                    .put("lastSeenMs", c.lastSeenMs)
                    .put("approved", c.approved)
            )
        }
        prefs.edit().putString(KEY_PAIRINGS, arr.toString()).commit()
    }

    private fun migrateLegacySinglePairing() {
        if (prefs.contains(KEY_PAIRINGS)) return
        val topic = prefs.getString(KEY_TOPIC, null)
        val key = secure.getString(KEY_AES, null) ?: prefs.getString(KEY_AES, null)
        if (topic.isNullOrBlank() || key.isNullOrBlank()) {
            prefs.edit().putString(KEY_PAIRINGS, "[]").apply()
            return
        }
        val id = UUID.randomUUID().toString()
        val deviceId = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString()
        val car = CarPairing(
            id = id,
            label = defaultLabel(topic),
            topic = topic,
            server = (prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER).trimEnd('/'),
            mode = DeliveryMode.fromWire(prefs.getString(KEY_MODE, DeliveryMode.AUTO.wire)),
            localUrl = prefs.getString(KEY_LOCAL_URL, "") ?: "",
            certPin = prefs.getString(KEY_CERT_PIN, "") ?: "",
            deviceId = deviceId,
            lastSeenMs = 0L,
            approved = true
        )
        savePairingsMeta(listOf(car))
        secure.edit().putString(secureKeyName(id), key).apply()
        secure.edit().remove(KEY_AES).apply()
        prefs.edit()
            .remove(KEY_TOPIC)
            .remove(KEY_AES)
            .remove(KEY_LOCAL_URL)
            .remove(KEY_CERT_PIN)
            .remove(KEY_DEVICE_ID)
            .remove(KEY_MODE)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "pinnacar_send"
        const val SECURE_PREFS_NAME = "pinnacar_send_secure"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        private const val KEY_PAIRINGS = "pairings"
        private const val KEY_TOPIC = "topic"
        private const val KEY_AES = "aes_key"
        private const val KEY_SERVER = "relay_server"
        private const val KEY_FROM = "from_name"
        private const val KEY_MODE = "delivery_mode"
        private const val KEY_LOCAL_URL = "local_url"
        private const val KEY_CERT_PIN = "lan_cert_pin"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_STABLE_DEVICE = "stable_device_id"
        private const val KEY_PAIR_NEXT_STEPS = "pair_next_steps"
        private const val KEY_QUEUE = "send_queue"
        private const val QUEUE_MAX_AGE_MS = 2L * 60L * 60L * 1000L
        /** Broken ANDROID_ID on some old emulators — treat as missing. */
        private const val BAD_ANDROID_ID = "9774d56d682e549c"

        fun secureKeyName(pairingId: String): String = "aes_key_$pairingId"

        fun normalizeAndroidId(raw: String?): String? {
            val id = raw?.trim().orEmpty()
            if (id.isBlank() || id.equals(BAD_ANDROID_ID, ignoreCase = true)) return null
            return "a_$id"
        }

        fun defaultLabel(topic: String): String {
            val suffix = topic.takeLast(6).ifBlank { "car" }
            return "Car $suffix"
        }

        fun parsePairingUri(uri: Uri): PairingData? =
            parsePairingLink(uri.toString())

        /** JVM-safe pairing parser — secrets only from #fragment (never query). */
        fun parsePairingLink(link: String): PairingData? {
            val uri = try {
                java.net.URI(link.trim())
            } catch (_: Exception) {
                return null
            }
            if (uri.scheme != "pinnacar" || uri.host != "pair") return null
            val frag = parseQuery(uri.rawFragment)
            fun param(name: String): String = frag[name]?.trim().orEmpty()

            val topic = param("t")
            val key = param("k")
            val server = param("s").ifBlank { DEFAULT_SERVER }.trimEnd('/')
            val mode = DeliveryMode.fromWire(param("m"))
            val localRaw = param("l").trimEnd('/')
            val localUrl = when {
                localRaw.isBlank() -> ""
                LanHttp.isAllowedLocalBase(localRaw) -> localRaw
                else -> ""
            }
            val certPin = param("c").lowercase()
            if (topic.isBlank() || key.isBlank()) return null
            if (!com.pinnacar.crypto.Crypto.isValidTopic(topic)) return null
            if (!LanHttp.isHttpsRelay(server)) return null
            val keyBytes = try {
                java.util.Base64.getDecoder().decode(key)
            } catch (_: Exception) {
                return null
            }
            if (keyBytes.size != 32) return null
            if (localUrl.startsWith("https://", ignoreCase = true) && certPin.length != 64) {
                return PairingData(topic, key, server, mode, localUrl = "", certPin = "")
            }
            return PairingData(
                topic = topic,
                keyBase64 = key,
                server = server,
                mode = mode,
                localUrl = localUrl,
                certPin = if (certPin.length == 64) certPin else ""
            )
        }

        private fun parseQuery(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return raw.split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) return@mapNotNull null
                val name = java.net.URLDecoder.decode(part.substring(0, i), Charsets.UTF_8)
                val value = java.net.URLDecoder.decode(part.substring(i + 1), Charsets.UTF_8)
                name to value
            }.toMap()
        }
    }
}

data class QueuedPin(
    val text: String,
    val label: String,
    val ts: Long,
    val pairingId: String = ""
)
