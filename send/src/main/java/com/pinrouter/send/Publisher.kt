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
        val payload = Crypto.newPayload(text, label, prefs.fromName, prefs.deviceId)
        val body = Crypto.encrypt(key, payload)
        if (body.toByteArray(Charsets.UTF_8).size > Crypto.MAX_CIPHERTEXT_BYTES * 2) {
            // Base64 expands ~4/3; reject absurd sizes early
            return Result.failure(IllegalStateException("too_large"))
        }
        return publishBody(prefs, topic, body)
    }

    fun publishBody(prefs: Prefs, topic: String, bodyB64: String): Result<Unit> {
        val mode = prefs.deliveryMode
        val local = prefs.localUrl
        return when (mode) {
            DeliveryMode.ONLINE -> postNtfy(prefs.relayServer, topic, bodyB64)
            DeliveryMode.LOCAL -> {
                if (local.isBlank()) Result.failure(IllegalStateException("no_local"))
                else postLocal(local, bodyB64)
            }
            DeliveryMode.AUTO -> {
                if (local.isNotBlank()) {
                    val localResult = postLocal(local, bodyB64)
                    if (localResult.isSuccess) return localResult
                }
                postNtfy(prefs.relayServer, topic, bodyB64)
            }
        }
    }

    fun flushQueue(prefs: Prefs): Int {
        if (!prefs.isPaired) return 0
        val remaining = mutableListOf<QueuedPin>()
        var sent = 0
        for (item in prefs.loadQueue()) {
            val result = encryptAndPublish(prefs, item.text, item.label)
            if (result.isSuccess) sent++ else remaining.add(item)
        }
        prefs.saveQueue(remaining)
        return sent
    }

    private fun postLocal(baseUrl: String, bodyB64: String): Result<Unit> {
        if (!LanHttp.isAllowedLocalBase(baseUrl)) {
            return Result.failure(IllegalStateException("local_not_private"))
        }
        return try {
            val url = URL("${baseUrl.trimEnd('/')}/pin")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 4_000
                doOutput = true
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyB64) }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) Result.success(Unit)
            else Result.failure(IllegalStateException("local_http_$code"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun postNtfy(server: String, topic: String, bodyB64: String): Result<Unit> {
        if (!LanHttp.isHttpsRelay(server)) {
            return Result.failure(IllegalStateException("relay_not_https"))
        }
        return try {
            val url = URL("${server.trimEnd('/')}/$topic")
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
