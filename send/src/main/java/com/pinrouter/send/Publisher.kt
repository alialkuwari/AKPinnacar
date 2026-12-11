package com.pinrouter.send

import com.pinrouter.crypto.Crypto
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object Publisher {
    private val MAP_URL = Regex(
        """https?://[^\s<>"']+""",
        RegexOption.IGNORE_CASE
    )
    private val MAP_HINT = Regex(
        """maps\.|goo\.gl|apple\.|waze\.|yandex\.|geo:|plus\.codes|here\.com|openstreetmap|2gis""",
        RegexOption.IGNORE_CASE
    )

    /** Prefer a map URL inside WhatsApp-style share text. */
    fun extractShareText(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val urls = MAP_URL.findAll(s).map { it.value.trimEnd('.', ',', ')', ';') }.toList()
        val prefer = urls.firstOrNull { MAP_HINT.containsMatchIn(it) }
        return prefer ?: urls.firstOrNull() ?: s
    }

    fun encryptAndPublish(
        prefs: Prefs,
        text: String,
        label: String = ""
    ): Result<Unit> {
        val topic = prefs.topic ?: return Result.failure(IllegalStateException("Not paired"))
        val key = prefs.keyBytes() ?: return Result.failure(IllegalStateException("Bad key"))
        val payload = Crypto.newPayload(text, label, prefs.fromName)
        val body = Crypto.encrypt(key, payload)
        return post(prefs.relayServer, topic, body)
    }

    private fun post(server: String, topic: String, bodyB64: String): Result<Unit> {
        return try {
            val url = URL("${server.trimEnd('/')}/${topic}")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyB64) }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) Result.success(Unit)
            else Result.failure(IllegalStateException("HTTP $code"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
