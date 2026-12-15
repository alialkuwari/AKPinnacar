package com.pinnacar.send

import android.util.Log
import com.pinnacar.crypto.Crypto
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

sealed class PublishResult {
    data object Ok : PublishResult()
    data object Revoked : PublishResult()
    data object Blocked : PublishResult()
    data object Rejected : PublishResult()
    data object Unreachable : PublishResult()
    data class NetworkError(val error: Throwable) : PublishResult()
}

object Publisher {
    /** Serialize relay traffic — Main + Share probes used to race and trip ntfy 429. */
    private val ntfyLock = Any()

    private val MAP_URL = Regex(
        """https?://[^\s<>"']+""",
        RegexOption.IGNORE_CASE
    )
    private val MAP_HINT = Regex(
        """maps\.|goo\.gl|apple\.|waze\.|yandex\.|geo:|plus\.codes|here\.com|openstreetmap|2gis""",
        RegexOption.IGNORE_CASE
    )

    fun extractShareText(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val urls = MAP_URL.findAll(s).map { it.value.trimEnd('.', ',', ')', ';') }.toList()
        val prefer = urls.firstOrNull { MAP_HINT.containsMatchIn(it) }
        return prefer ?: urls.firstOrNull() ?: s
    }

    fun encryptAndPublish(
        prefs: Prefs,
        pairing: CarPairing,
        text: String,
        label: String = ""
    ): PublishResult {
        val key = prefs.keyBytes(pairing)
            ?: return PublishResult.NetworkError(IllegalStateException("Bad key"))
        val payload = Crypto.newPayload(text, label, prefs.fromName, pairing.deviceId)
        val body = Crypto.encrypt(key, payload)
        if (body.toByteArray(Charsets.UTF_8).size > Crypto.MAX_CIPHERTEXT_BYTES * 2) {
            return PublishResult.NetworkError(IllegalStateException("too_large"))
        }
        return publishBody(prefs, pairing, body, expectAckForPinId = payload.id)
    }

    fun publishUnpair(prefs: Prefs, pairing: CarPairing): PublishResult {
        val key = prefs.keyBytes(pairing)
            ?: return PublishResult.NetworkError(IllegalStateException("Bad key"))
        val payload = Crypto.newUnpairPayload(prefs.fromName, pairing.deviceId)
        val body = Crypto.encrypt(key, payload)
        return publishBody(prefs, pairing, body, expectAckForPinId = null)
    }

    /** Short connectivity probe; updates lastSeenMs on success. */
    fun probe(prefs: Prefs, pairing: CarPairing): Boolean {
        val key = prefs.keyBytes(pairing) ?: return false
        val payload = Crypto.newPingPayload(prefs.fromName, pairing.deviceId)
        val body = Crypto.encrypt(key, payload)
        val ok = when (pairing.mode) {
            DeliveryMode.LOCAL -> {
                if (pairing.localUrl.isBlank()) false
                else probeLocal(prefs, pairing, body)
            }
            DeliveryMode.ONLINE -> {
                val notBeforeMs = System.currentTimeMillis() - CONTROL_SKEW_MS
                val posted = postNtfy(pairing.server, pairing.topic, body, Crypto.NTFY_PING_TITLE)
                if (posted !is PublishResult.Ok) false
                else {
                    pollForOutcome(
                        pairing, key,
                        wantAckPinId = null,
                        wantPongPingId = payload.id,
                        notBeforeMs = notBeforeMs,
                        initialDelayMs = 250L,
                        attempts = 6,
                        delayMs = 400L
                    ) == PublishResult.Ok
                }
            }
            DeliveryMode.AUTO -> {
                if (pairing.localUrl.isNotBlank() && probeLocal(prefs, pairing, body)) true
                else {
                    val notBeforeMs = System.currentTimeMillis() - CONTROL_SKEW_MS
                    val posted = postNtfy(pairing.server, pairing.topic, body, Crypto.NTFY_PING_TITLE)
                    if (posted !is PublishResult.Ok) false
                    else {
                        pollForOutcome(
                            pairing, key,
                            wantAckPinId = null,
                            wantPongPingId = payload.id,
                            notBeforeMs = notBeforeMs,
                            initialDelayMs = 250L,
                            attempts = 6,
                            delayMs = 400L
                        ) == PublishResult.Ok
                    }
                }
            }
        }
        if (ok) prefs.touchLastSeen(pairing.id)
        return ok
    }

    private fun probeLocal(prefs: Prefs, pairing: CarPairing, bodyB64: String): Boolean {
        return when (val r = postLocalRaw(prefs, pairing, bodyB64)) {
            is LocalHttpResult.Pong, is LocalHttpResult.Acked, is LocalHttpResult.PairOk -> true
            else -> false
        }
    }

    /**
     * After QR scan: ask the car to Approve this device. Blocks until pair-ok, revoke, or timeout.
     */
    fun requestPairApproval(prefs: Prefs, pairing: CarPairing): PublishResult {
        val key = prefs.keyBytes(pairing)
            ?: return PublishResult.NetworkError(IllegalStateException("Bad key"))
        // Ignore older blocked/rejected/pair-ok still sitting in ntfy since= history.
        val notBeforeMs = System.currentTimeMillis() - CONTROL_SKEW_MS
        return when (pairing.mode) {
            DeliveryMode.LOCAL -> waitLocalPairOk(
                prefs, pairing, key, notBeforeMs, alsoPollNtfy = false
            )
            DeliveryMode.ONLINE -> {
                val payload = Crypto.newPairRequestPayload(prefs.fromName, pairing.deviceId)
                val body = Crypto.encrypt(key, payload)
                val posted = postNtfy(
                    pairing.server, pairing.topic, body, title = null
                )
                if (posted !is PublishResult.Ok) return posted
                pollForOutcome(
                    pairing, key,
                    wantAckPinId = null,
                    wantPongPingId = null,
                    wantPairOk = true,
                    notBeforeMs = notBeforeMs,
                    initialDelayMs = 250L,
                    attempts = 50,
                    delayMs = 500L
                )
            }
            DeliveryMode.AUTO -> {
                if (pairing.localUrl.isNotBlank()) {
                    when (
                        val local = waitLocalPairOk(
                            prefs, pairing, key, notBeforeMs,
                            attempts = 24,
                            alsoPollNtfy = true
                        )
                    ) {
                        is PublishResult.Ok,
                        is PublishResult.Revoked,
                        is PublishResult.Blocked,
                        is PublishResult.Rejected -> return local
                        else -> Unit
                    }
                }
                val payload = Crypto.newPairRequestPayload(prefs.fromName, pairing.deviceId)
                val body = Crypto.encrypt(key, payload)
                val posted = postNtfy(
                    pairing.server, pairing.topic, body, title = null
                )
                if (posted !is PublishResult.Ok) return posted
                pollForOutcome(
                    pairing, key,
                    wantAckPinId = null,
                    wantPongPingId = null,
                    wantPairOk = true,
                    notBeforeMs = notBeforeMs,
                    initialDelayMs = 250L,
                    attempts = 50,
                    delayMs = 500L
                )
            }
        }
    }

    /** Fresh ciphertext each try — reusing one body hits HU alreadySeen and never gets pair-ok. */
    private fun waitLocalPairOk(
        prefs: Prefs,
        pairing: CarPairing,
        key: ByteArray,
        notBeforeMs: Long,
        attempts: Int = 40,
        alsoPollNtfy: Boolean
    ): PublishResult {
        var consecutiveFails = 0
        repeat(attempts) { i ->
            if (i > 0) {
                try {
                    Thread.sleep(600L)
                } catch (_: InterruptedException) {
                    return PublishResult.Unreachable
                }
            }
            val payload = Crypto.newPairRequestPayload(prefs.fromName, pairing.deviceId)
            val body = Crypto.encrypt(key, payload)
            when (val r = postLocalRaw(prefs, pairing, body)) {
                is LocalHttpResult.PairOk -> return PublishResult.Ok
                is LocalHttpResult.Revoked -> return PublishResult.Revoked
                is LocalHttpResult.Blocked -> return PublishResult.Blocked
                is LocalHttpResult.Rejected -> return PublishResult.Rejected
                is LocalHttpResult.Pending -> {
                    consecutiveFails = 0
                    // Approve/Block/Reject may arrive over ntfy while LAN only returns pending.
                    if (alsoPollNtfy && i % 2 == 1) {
                        when (
                            val hit = pollOnce(
                                pairing.server, pairing.topic, key, pairing.deviceId,
                                wantAckPinId = null,
                                wantPongPingId = null,
                                wantPairOk = true,
                                notBeforeMs = notBeforeMs
                            )
                        ) {
                            PollHit.PairOk -> return PublishResult.Ok
                            PollHit.Revoked -> return PublishResult.Revoked
                            PollHit.Blocked -> return PublishResult.Blocked
                            PollHit.Rejected -> return PublishResult.Rejected
                            else -> Unit
                        }
                    }
                }
                is LocalHttpResult.Failed -> {
                    consecutiveFails++
                    // LAN unreachable (emu isolation, wrong Wi‑Fi): bail so Auto can use Online
                    // and Local-only can offer a mode switch without waiting a full minute.
                    if (consecutiveFails >= 3) return r.error
                    if (i == attempts - 1) return r.error
                }
                else -> Unit
            }
        }
        return PublishResult.Unreachable
    }

    fun publishBody(
        prefs: Prefs,
        pairing: CarPairing,
        bodyB64: String,
        expectAckForPinId: String?
    ): PublishResult {
        val key = prefs.keyBytes(pairing)
            ?: return PublishResult.NetworkError(IllegalStateException("Bad key"))
        val notBeforeMs = System.currentTimeMillis() - CONTROL_SKEW_MS
        return when (pairing.mode) {
            DeliveryMode.ONLINE -> {
                val posted = postNtfy(pairing.server, pairing.topic, bodyB64, title = null)
                if (posted !is PublishResult.Ok) return posted
                if (expectAckForPinId == null) return PublishResult.Ok
                val outcome = pollForOutcome(
                    pairing, key,
                    wantAckPinId = expectAckForPinId,
                    wantPongPingId = null,
                    notBeforeMs = notBeforeMs,
                    initialDelayMs = 300L,
                    attempts = 12,
                    delayMs = 450L
                )
                if (outcome is PublishResult.Ok) prefs.touchLastSeen(pairing.id)
                outcome
            }
            DeliveryMode.LOCAL -> {
                if (pairing.localUrl.isBlank()) {
                    return PublishResult.NetworkError(IllegalStateException("no_local"))
                }
                when (val r = postLocalRaw(prefs, pairing, bodyB64)) {
                    is LocalHttpResult.Acked, is LocalHttpResult.PairOk -> {
                        prefs.touchLastSeen(pairing.id)
                        PublishResult.Ok
                    }
                    is LocalHttpResult.Pong -> {
                        prefs.touchLastSeen(pairing.id)
                        PublishResult.Ok
                    }
                    is LocalHttpResult.Pending -> PublishResult.Unreachable
                    is LocalHttpResult.Revoked -> PublishResult.Revoked
                    is LocalHttpResult.Blocked -> PublishResult.Blocked
                    is LocalHttpResult.Rejected -> PublishResult.Rejected
                    is LocalHttpResult.Failed -> r.error
                }
            }
            DeliveryMode.AUTO -> {
                if (pairing.localUrl.isNotBlank()) {
                    when (val r = postLocalRaw(prefs, pairing, bodyB64)) {
                        is LocalHttpResult.Acked, is LocalHttpResult.Pong, is LocalHttpResult.PairOk -> {
                            prefs.touchLastSeen(pairing.id)
                            return PublishResult.Ok
                        }
                        is LocalHttpResult.Revoked -> return PublishResult.Revoked
                        is LocalHttpResult.Blocked -> return PublishResult.Blocked
                        is LocalHttpResult.Rejected -> return PublishResult.Rejected
                        is LocalHttpResult.Pending, is LocalHttpResult.Failed -> Unit
                    }
                }
                val posted = postNtfy(pairing.server, pairing.topic, bodyB64, title = null)
                if (posted !is PublishResult.Ok) return posted
                if (expectAckForPinId == null) return PublishResult.Ok
                val outcome = pollForOutcome(
                    pairing, key,
                    wantAckPinId = expectAckForPinId,
                    wantPongPingId = null,
                    notBeforeMs = notBeforeMs,
                    initialDelayMs = 300L,
                    attempts = 12,
                    delayMs = 450L
                )
                if (outcome is PublishResult.Ok) prefs.touchLastSeen(pairing.id)
                outcome
            }
        }
    }

    fun flushQueue(prefs: Prefs): PublishResult {
        if (!prefs.isPaired) return PublishResult.Ok
        val remaining = mutableListOf<QueuedPin>()
        val items = prefs.loadQueue()
        for ((index, item) in items.withIndex()) {
            val car = prefs.pairing(item.pairingId)?.takeIf { it.approved }
                ?: prefs.listApprovedPairings().firstOrNull()
            if (car == null) continue
            when (val result = encryptAndPublish(prefs, car, item.text, item.label)) {
                is PublishResult.Ok -> Unit
                is PublishResult.Revoked -> {
                    prefs.removePairing(car.id)
                    prefs.saveQueue(emptyList())
                    return PublishResult.Revoked
                }
                is PublishResult.Blocked -> {
                    prefs.removePairing(car.id)
                    prefs.saveQueue(emptyList())
                    return PublishResult.Blocked
                }
                is PublishResult.Rejected -> {
                    prefs.removePairing(car.id)
                    prefs.saveQueue(emptyList())
                    return PublishResult.Rejected
                }
                is PublishResult.Unreachable -> remaining.add(item)
                is PublishResult.NetworkError -> {
                    remaining.add(item)
                    // Rate-limit: keep the rest queued; don't dig a deeper 429 hole.
                    if (result.error.message?.contains("429") == true) {
                        remaining.addAll(items.drop(index + 1))
                        break
                    }
                }
            }
        }
        prefs.saveQueue(remaining)
        return PublishResult.Ok
    }

    private sealed class LocalHttpResult {
        data object Acked : LocalHttpResult()
        data object Pong : LocalHttpResult()
        data object Pending : LocalHttpResult()
        data object PairOk : LocalHttpResult()
        data object Revoked : LocalHttpResult()
        data object Blocked : LocalHttpResult()
        data object Rejected : LocalHttpResult()
        data class Failed(val error: PublishResult) : LocalHttpResult()
    }

    private fun postLocal(
        prefs: Prefs,
        pairing: CarPairing,
        bodyB64: String
    ): PublishResult {
        return when (val r = postLocalRaw(prefs, pairing, bodyB64)) {
            is LocalHttpResult.Acked, is LocalHttpResult.Pong, is LocalHttpResult.PairOk ->
                PublishResult.Ok
            is LocalHttpResult.Pending -> PublishResult.Unreachable
            is LocalHttpResult.Revoked -> PublishResult.Revoked
            is LocalHttpResult.Blocked -> PublishResult.Blocked
            is LocalHttpResult.Rejected -> PublishResult.Rejected
            is LocalHttpResult.Failed -> r.error
        }
    }

    private fun postLocalRaw(
        prefs: Prefs,
        pairing: CarPairing,
        bodyB64: String
    ): LocalHttpResult {
        val baseUrl = pairing.localUrl
        if (!LanHttp.isAllowedLocalBase(baseUrl)) {
            return LocalHttpResult.Failed(PublishResult.NetworkError(IllegalStateException("local_not_private")))
        }
        val key = prefs.keyBytes(pairing)
            ?: return LocalHttpResult.Failed(PublishResult.NetworkError(IllegalStateException("Bad key")))
        return try {
            val url = URL("${baseUrl.trimEnd('/')}/pin")
            val ts = System.currentTimeMillis() / 1000L
            val sig = Crypto.lanSign(key, bodyB64, ts)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2_500
                readTimeout = 4_000
                doOutput = true
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                setRequestProperty(Crypto.LAN_AUTH_HEADER, "Bearer $sig")
                setRequestProperty(Crypto.LAN_TS_HEADER, ts.toString())
                if (this is HttpsURLConnection) {
                    val pin = pairing.certPin
                    if (pin.length == 64) LanSsl.applyPin(this, pin)
                    else throw IllegalStateException("local_pin_missing")
                }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyB64) }
            val code = conn.responseCode
            val respBody = try {
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                stream?.bufferedReader()?.readText().orEmpty().trim()
            } catch (_: Exception) {
                ""
            }
            conn.disconnect()
            when {
                code == 403 && respBody.equals("revoked", ignoreCase = true) ->
                    LocalHttpResult.Revoked
                code == 403 && respBody.equals("blocked", ignoreCase = true) ->
                    LocalHttpResult.Blocked
                code == 403 && respBody.equals("rejected", ignoreCase = true) ->
                    LocalHttpResult.Rejected
                code in 200..299 && respBody.equals("pong", ignoreCase = true) ->
                    LocalHttpResult.Pong
                code in 200..299 && respBody.equals("pending", ignoreCase = true) ->
                    LocalHttpResult.Pending
                code in 200..299 && respBody.equals("pair-ok", ignoreCase = true) ->
                    LocalHttpResult.PairOk
                code in 200..299 && (
                    respBody.equals("acked", ignoreCase = true) || respBody.isEmpty()
                    ) -> LocalHttpResult.Acked
                code in 200..299 -> LocalHttpResult.Acked
                else -> LocalHttpResult.Failed(
                    PublishResult.NetworkError(IllegalStateException("local_http_$code"))
                )
            }
        } catch (e: Exception) {
            LocalHttpResult.Failed(PublishResult.NetworkError(e))
        }
    }

    private fun postNtfy(
        server: String,
        topic: String,
        bodyB64: String,
        title: String?
    ): PublishResult {
        if (!LanHttp.isHttpsRelay(server)) {
            return PublishResult.NetworkError(IllegalStateException("relay_not_https"))
        }
        synchronized(ntfyLock) {
            var last: PublishResult = PublishResult.NetworkError(IllegalStateException("ntfy_post"))
            // At most 2 tries; on 429 wait once (extra retries dig a deeper rate-limit hole).
            repeat(2) { attempt ->
                last = try {
                    val url = URL("${server.trimEnd('/')}/$topic")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        doOutput = true
                        setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                        // Default Java UA is heavily rate-limited on ntfy.sh from emulators.
                        setRequestProperty(
                            "User-Agent",
                            "PinnacarClient/1.2 (Android)"
                        )
                        if (!title.isNullOrBlank()) setRequestProperty("Title", title)
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyB64) }
                    val code = conn.responseCode
                    val retryAfter = conn.getHeaderField("Retry-After")?.toLongOrNull()
                    conn.disconnect()
                    if (code in 200..299) return PublishResult.Ok
                    Log.w("PinnacarSend", "ntfy POST HTTP $code attempt=${attempt + 1}")
                    if (code == 429 && attempt == 0) {
                        val waitMs = ((retryAfter ?: 15L) * 1000L).coerceIn(5_000L, 30_000L)
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            return PublishResult.NetworkError(IllegalStateException("HTTP 429"))
                        }
                    } else if (code != 429 && attempt == 0) {
                        try {
                            Thread.sleep(400L)
                        } catch (_: InterruptedException) {
                            return PublishResult.NetworkError(IllegalStateException("HTTP $code"))
                        }
                    }
                    PublishResult.NetworkError(IllegalStateException("HTTP $code"))
                } catch (e: Exception) {
                    Log.w(
                        "PinnacarSend",
                        "ntfy POST fail attempt=${attempt + 1}: ${e.javaClass.simpleName}: ${e.message}"
                    )
                    if (attempt == 0) {
                        try {
                            Thread.sleep(400L)
                        } catch (_: InterruptedException) {
                            return PublishResult.NetworkError(e)
                        }
                    }
                    PublishResult.NetworkError(e)
                }
            }
            return last
        }
    }

    private fun pollForOutcome(
        pairing: CarPairing,
        key: ByteArray,
        wantAckPinId: String?,
        wantPongPingId: String?,
        wantPairOk: Boolean = false,
        notBeforeMs: Long,
        initialDelayMs: Long = 1_000L,
        attempts: Int = 10,
        delayMs: Long = 800L
    ): PublishResult {
        if (!LanHttp.isHttpsRelay(pairing.server)) return PublishResult.Unreachable
        try {
            Thread.sleep(initialDelayMs)
        } catch (_: InterruptedException) {
            return PublishResult.Unreachable
        }
        repeat(attempts) { i ->
            if (i > 0) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    return PublishResult.Unreachable
                }
            }
            when (
                val hit = pollOnce(
                    pairing.server, pairing.topic, key, pairing.deviceId,
                    wantAckPinId, wantPongPingId, wantPairOk, notBeforeMs
                )
            ) {
                PollHit.Ack, PollHit.Pong, PollHit.PairOk -> return PublishResult.Ok
                PollHit.Revoked -> return PublishResult.Revoked
                PollHit.Blocked -> return PublishResult.Blocked
                PollHit.Rejected -> return PublishResult.Rejected
                PollHit.None -> Unit
            }
        }
        return PublishResult.Unreachable
    }

    private enum class PollHit { Ack, Pong, PairOk, Revoked, Blocked, Rejected, None }

    /**
     * Read recent ntfy messages and pick the newest matching control/ack for this device.
     * [notBeforeMs] drops stale blocked/rejected/pair-ok left in since= history after Unblock.
     */
    private fun pollOnce(
        server: String,
        topic: String,
        key: ByteArray,
        myDeviceId: String,
        wantAckPinId: String?,
        wantPongPingId: String?,
        wantPairOk: Boolean = false,
        notBeforeMs: Long = 0L
    ): PollHit {
        return try {
            // since=1m is enough with notBeforeMs; shorter than 2m cuts stale volume.
            val url = URL("${server.trimEnd('/')}/$topic/json?poll=1&since=1m")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 5_000
                setRequestProperty("Accept", "application/x-ndjson, application/json")
                setRequestProperty("User-Agent", "PinnacarClient/1.2 (Android)")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return PollHit.None
            }
            var bestHit = PollHit.None
            var bestTs = Long.MIN_VALUE
            fun consider(hit: PollHit, ts: Long) {
                if (ts < notBeforeMs) return
                if (ts >= bestTs) {
                    bestTs = ts
                    bestHit = hit
                }
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val obj = try {
                        JSONObject(line)
                    } catch (_: Exception) {
                        continue
                    }
                    if (obj.optString("event", "") != "message") continue
                    val title = obj.optString("title", "")
                    val body = obj.optString("message", obj.optString("body", ""))
                    if (body.isBlank()) continue
                    val titleLower = title.lowercase()
                    val interesting = title.isBlank() ||
                        titleLower == Crypto.NTFY_REVOKED_TITLE.lowercase() ||
                        titleLower == Crypto.NTFY_BLOCKED_TITLE.lowercase() ||
                        titleLower == Crypto.NTFY_REJECTED_TITLE.lowercase() ||
                        titleLower == Crypto.NTFY_ACK_TITLE.lowercase() ||
                        titleLower == Crypto.NTFY_PONG_TITLE.lowercase() ||
                        titleLower == Crypto.NTFY_PAIR_OK_TITLE.lowercase()
                    if (!interesting) continue
                    val payload = Crypto.decryptAndValidate(
                        key = key,
                        ciphertextB64 = body,
                        alreadySeen = { false }
                    ) ?: continue
                    if (Crypto.isRevokedCommand(payload) &&
                        payload.deviceId.ifBlank { "" } == myDeviceId
                    ) {
                        consider(PollHit.Revoked, payload.ts)
                        continue
                    }
                    if (Crypto.isBlockedCommand(payload) &&
                        payload.deviceId.ifBlank { "" } == myDeviceId
                    ) {
                        consider(PollHit.Blocked, payload.ts)
                        continue
                    }
                    if (Crypto.isRejectedCommand(payload) &&
                        payload.deviceId.ifBlank { "" } == myDeviceId
                    ) {
                        consider(PollHit.Rejected, payload.ts)
                        continue
                    }
                    if (wantPairOk &&
                        Crypto.isPairOkCommand(payload) &&
                        payload.deviceId.ifBlank { "" } == myDeviceId
                    ) {
                        consider(PollHit.PairOk, payload.ts)
                        continue
                    }
                    if (wantAckPinId != null &&
                        Crypto.isAckCommand(payload) &&
                        payload.label == wantAckPinId
                    ) {
                        consider(PollHit.Ack, payload.ts)
                        continue
                    }
                    if (wantPongPingId != null &&
                        Crypto.isPongCommand(payload) &&
                        payload.label == wantPongPingId
                    ) {
                        consider(PollHit.Pong, payload.ts)
                        continue
                    }
                }
            }
            conn.disconnect()
            bestHit
        } catch (_: Exception) {
            PollHit.None
        }
    }

    /**
     * Ignore control messages older than this wait. Small skew covers HU/client clock drift
     * without keeping a just-issued Block/Reject alive across an immediate Retry.
     */
    private const val CONTROL_SKEW_MS = 1_500L
}
