package com.pinrouter.send

import android.content.Context
import android.net.Uri
import android.util.Base64

class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val isPaired: Boolean
        get() = !topic.isNullOrBlank() && !keyBase64.isNullOrBlank()

    var topic: String?
        get() = prefs.getString(KEY_TOPIC, null)
        set(value) = prefs.edit().putString(KEY_TOPIC, value).apply()

    var keyBase64: String?
        get() = prefs.getString(KEY_AES, null)
        set(value) = prefs.edit().putString(KEY_AES, value).apply()

    var relayServer: String
        get() = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString(KEY_SERVER, value.trimEnd('/')).apply()

    var fromName: String
        get() = prefs.getString(KEY_FROM, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FROM, value.trim()).apply()

    /** "system" | "en" | "ar" */
    var appLanguage: String
        get() = prefs.getString(KEY_LANG, LocaleHelper.SYSTEM) ?: LocaleHelper.SYSTEM
        set(value) = prefs.edit().putString(KEY_LANG, value).apply()

    fun keyBytes(): ByteArray? {
        val b64 = keyBase64 ?: return null
        return try {
            Base64.decode(b64, Base64.DEFAULT).takeIf { it.size == 32 }
        } catch (_: Exception) {
            null
        }
    }

    fun savePairing(topic: String, keyBase64: String, server: String) {
        prefs.edit()
            .putString(KEY_TOPIC, topic)
            .putString(KEY_AES, keyBase64)
            .putString(KEY_SERVER, server.trimEnd('/').ifBlank { DEFAULT_SERVER })
            .apply()
    }

    fun clearPairing() {
        prefs.edit()
            .remove(KEY_TOPIC)
            .remove(KEY_AES)
            .putString(KEY_SERVER, DEFAULT_SERVER)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "pinrouter_send"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        private const val KEY_TOPIC = "topic"
        private const val KEY_AES = "aes_key"
        private const val KEY_SERVER = "relay_server"
        private const val KEY_FROM = "from_name"

        fun parsePairingUri(uri: Uri): Triple<String, String, String>? =
            parsePairingLink(uri.toString())

        /** JVM-safe pairing parser (unit tests + deep links). */
        fun parsePairingLink(link: String): Triple<String, String, String>? {
            val uri = try {
                java.net.URI(link.trim())
            } catch (_: Exception) {
                return null
            }
            if (uri.scheme != "pinrouter" || uri.host != "pair") return null
            val q = parseQuery(uri.rawQuery)
            val topic = q["t"]?.trim().orEmpty()
            val key = q["k"]?.trim().orEmpty()
            val server = (q["s"] ?: DEFAULT_SERVER).trim().trimEnd('/')
            if (topic.isBlank() || key.isBlank()) return null
            val keyBytes = try {
                java.util.Base64.getDecoder().decode(key)
            } catch (_: Exception) {
                return null
            }
            if (keyBytes.size != 32) return null
            return Triple(topic, key, server.ifBlank { DEFAULT_SERVER })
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
