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

        fun parsePairingUri(uri: Uri): Triple<String, String, String>? {
            if (uri.scheme != "pinrouter" || uri.host != "pair") return null
            val topic = uri.getQueryParameter("t")?.trim().orEmpty()
            val key = uri.getQueryParameter("k")?.trim().orEmpty()
            val server = (uri.getQueryParameter("s") ?: DEFAULT_SERVER).trim().trimEnd('/')
            if (topic.isBlank() || key.isBlank()) return null
            val keyBytes = try {
                Base64.decode(key, Base64.DEFAULT)
            } catch (_: Exception) {
                return null
            }
            if (keyBytes.size != 32) return null
            return Triple(topic, key, server.ifBlank { DEFAULT_SERVER })
        }
    }
}
