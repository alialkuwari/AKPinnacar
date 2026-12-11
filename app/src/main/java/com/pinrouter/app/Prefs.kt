package com.pinrouter.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import java.security.SecureRandom
import java.util.UUID

class Prefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var topic: String
        get() = prefs.getString(KEY_TOPIC, null) ?: resetChannel().first
        set(value) = prefs.edit().putString(KEY_TOPIC, value).apply()

    var keyBase64: String
        get() {
            val existing = prefs.getString(KEY_AES, null)
            if (existing != null) return existing
            return resetChannel().second
        }
        set(value) = prefs.edit().putString(KEY_AES, value).apply()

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
        set(value) = prefs.edit().putString(KEY_RADARBOT_PKG, value).apply()

    var lastMessageId: String
        get() = prefs.getString(KEY_LAST_MSG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_MSG, value).apply()

    fun keyBytes(): ByteArray = Base64.decode(keyBase64, Base64.NO_WRAP)

    /** Creates a new topic + AES key. Returns Pair(topic, keyBase64). */
    fun resetChannel(): Pair<String, String> {
        val newTopic = "pr_" + UUID.randomUUID().toString().replace("-", "")
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val keyB64 = Base64.encodeToString(key, Base64.NO_WRAP)
        prefs.edit()
            .putString(KEY_TOPIC, newTopic)
            .putString(KEY_AES, keyB64)
            .putString(KEY_LAST_MSG, "")
            .putString(KEY_SEEN_IDS, "")
            .apply()
        return newTopic to keyB64
    }

    /**
     * Deep link for the phone app (Send to Car). Camera QR scan opens
     * `com.pinrouter.send` via pinrouter://pair — no browser.
     */
    fun pairingUrl(): String {
        return Uri.Builder()
            .scheme("pinrouter")
            .authority("pair")
            .appendQueryParameter("t", topic)
            .appendQueryParameter("k", keyBase64)
            .appendQueryParameter("s", relayServer.trimEnd('/'))
            .build()
            .toString()
    }

    /** Legacy web sender URL + fragment (iOS / optional). */
    fun webPairingUrl(): String {
        val base = senderPageUrl.trim()
        val fragment = "t=$topic&k=$keyBase64&s=${relayServer.trimEnd('/')}"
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

    companion object {
        const val PREFS_NAME = "pinrouter"
        const val KEY_LANG = "app_language"
        const val DEFAULT_SERVER = "https://ntfy.sh"
        /** GitHub Pages deploy of sender/ (see .github/workflows/pages.yml). */
        const val DEFAULT_SENDER_URL = "https://alialkuwari.github.io/AKPinnacar/"
        private const val KEY_TOPIC = "topic"
        private const val KEY_AES = "aes_key"
        private const val KEY_SERVER = "relay_server"
        private const val KEY_SENDER_URL = "sender_url"
        private const val KEY_MAPS_PREVIEW = "maps_preview"
        private const val KEY_RADARBOT_PKG = "radarbot_pkg"
        private const val KEY_LAST_MSG = "last_msg_id"
        private const val KEY_SEEN_IDS = "seen_ids"
        private const val MAX_SEEN = 200

        /** Replace blank / placeholder host with the hosted PWA URL. */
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
    }
}
