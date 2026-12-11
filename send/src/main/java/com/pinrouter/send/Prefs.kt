package com.pinrouter.send

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.pinrouter.crypto.Crypto
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PairingData(
    val topic: String,
    val keyBase64: String,
    val server: String,
    val mode: DeliveryMode,
    val localUrl: String,
    val pinHash: String
)

class Prefs(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secure = SecurePrefs.open(appContext, SECURE_PREFS_NAME)

    init {
        SecurePrefs.migrateKey(prefs, secure, KEY_AES)
    }

    val isPaired: Boolean
        get() = !topic.isNullOrBlank() && !keyBase64.isNullOrBlank()

    var topic: String?
        get() = prefs.getString(KEY_TOPIC, null)
        set(value) = prefs.edit().putString(KEY_TOPIC, value).apply()

    var keyBase64: String?
        get() = secure.getString(KEY_AES, null)
        set(value) {
            if (value == null) secure.edit().remove(KEY_AES).apply()
            else secure.edit().putString(KEY_AES, value).apply()
            prefs.edit().remove(KEY_AES).apply()
        }

    var relayServer: String
        get() = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString(KEY_SERVER, value.trimEnd('/')).apply()

    var fromName: String
        get() = prefs.getString(KEY_FROM, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FROM, value.trim()).apply()

    var appLanguage: String
        get() = prefs.getString(KEY_LANG, LocaleHelper.SYSTEM) ?: LocaleHelper.SYSTEM
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    var deliveryMode: DeliveryMode
        get() = DeliveryMode.fromWire(prefs.getString(KEY_MODE, DeliveryMode.ONLINE.wire))
        set(value) = prefs.edit().putString(KEY_MODE, value.wire).apply()

    var localUrl: String
        get() = prefs.getString(KEY_LOCAL_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LOCAL_URL, value.trim().trimEnd('/')).apply()

    var deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            return id
        }
        set(value) = prefs.edit().putString(KEY_DEVICE_ID, value).apply()

    fun keyBytes(): ByteArray? {
        val b64 = keyBase64 ?: return null
        return try {
            Base64.decode(b64, Base64.DEFAULT).takeIf { it.size == 32 }
        } catch (_: Exception) {
            null
        }
    }

    fun savePairing(data: PairingData) {
        prefs.edit()
            .putString(KEY_TOPIC, data.topic)
            .putString(KEY_SERVER, data.server.trimEnd('/').ifBlank { DEFAULT_SERVER })
            .putString(KEY_MODE, data.mode.wire)
            .putString(KEY_LOCAL_URL, data.localUrl.trim().trimEnd('/'))
            .apply()
        keyBase64 = data.keyBase64
    }

    fun clearPairing() {
        prefs.edit()
            .remove(KEY_TOPIC)
            .putString(KEY_SERVER, DEFAULT_SERVER)
            .putString(KEY_MODE, DeliveryMode.ONLINE.wire)
            .remove(KEY_LOCAL_URL)
            .apply()
        keyBase64 = null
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
                            ts = o.getLong("ts")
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
            )
        }
        prefs.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }

    fun enqueue(text: String, label: String) {
        val q = loadQueue().toMutableList()
        q.add(QueuedPin(text, label, System.currentTimeMillis()))
        saveQueue(q)
    }

    companion object {
        const val PREFS_NAME = "pinrouter_send"
        const val SECURE_PREFS_NAME = "pinrouter_send_secure"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        private const val KEY_TOPIC = "topic"
        private const val KEY_AES = "aes_key"
        private const val KEY_SERVER = "relay_server"
        private const val KEY_FROM = "from_name"
        private const val KEY_MODE = "delivery_mode"
        private const val KEY_LOCAL_URL = "local_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_QUEUE = "send_queue"
        private const val QUEUE_MAX_AGE_MS = 2L * 60L * 60L * 1000L

        fun parsePairingUri(uri: Uri): PairingData? =
            parsePairingLink(uri.toString())

        /** JVM-safe pairing parser — secrets from #fragment (query fallback for old QRs). */
        fun parsePairingLink(link: String): PairingData? {
            val uri = try {
                java.net.URI(link.trim())
            } catch (_: Exception) {
                return null
            }
            if (uri.scheme != "pinrouter" || uri.host != "pair") return null
            val frag = parseQuery(uri.rawFragment)
            val q = parseQuery(uri.rawQuery)
            fun param(name: String): String =
                frag[name]?.trim().orEmpty().ifBlank { q[name]?.trim().orEmpty() }

            val topic = param("t")
            val key = param("k")
            val server = param("s").ifBlank { DEFAULT_SERVER }.trimEnd('/')
            val mode = DeliveryMode.fromWire(param("m"))
            val localUrl = param("l").trimEnd('/')
            val pinHash = param("ph")
            if (topic.isBlank() || key.isBlank()) return null
            if (pinHash.isBlank()) return null
            val keyBytes = try {
                java.util.Base64.getDecoder().decode(key)
            } catch (_: Exception) {
                return null
            }
            if (keyBytes.size != 32) return null
            return PairingData(
                topic = topic,
                keyBase64 = key,
                server = server.ifBlank { DEFAULT_SERVER },
                mode = mode,
                localUrl = localUrl,
                pinHash = pinHash
            )
        }

        fun verifyPin(pin: String, data: PairingData): Boolean =
            Crypto.verifyPairingPin(pin, data.topic, data.pinHash)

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
    val ts: Long
)
