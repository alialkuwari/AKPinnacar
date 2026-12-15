package com.pinnacar.app

import android.content.Context
import android.content.res.AssetManager
import com.pinnacar.crypto.Crypto
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocketFactory

/**
 * TLS LAN listener: serves bundled sender/ assets and POST /pin (HMAC-authed).
 * Binds a private LAN address only; caps concurrency and rate-limits peers.
 */
class LocalPinServer(
    private val port: Int,
    private val bindHost: String,
    private val sslServerSocketFactory: SSLServerSocketFactory,
    private val assets: AssetManager,
    private val aesKey: ByteArray,
    private val onCiphertext: (String) -> IngestResult
) {
    private val running = AtomicBoolean(false)
    private val activeClients = AtomicInteger(0)
    private val unauthHits = ConcurrentHashMap<String, WindowCounter>()
    private val authedHits = ConcurrentHashMap<String, WindowCounter>()
    private val authedGlobal = WindowCounter()
    @Volatile private var server: ServerSocket? = null
    @Volatile private var thread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread({
            try {
                val ss = sslServerSocketFactory.createServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName(bindHost), port))
                server = ss
                while (running.get()) {
                    try {
                        val socket = ss.accept()
                        if (activeClients.get() >= MAX_CONCURRENT) {
                            try {
                                respondText(socket, 503, "Busy")
                            } catch (_: Exception) {
                            } finally {
                                try {
                                    socket.close()
                                } catch (_: Exception) {
                                }
                            }
                            continue
                        }
                        activeClients.incrementAndGet()
                        Thread {
                            try {
                                handleClient(socket)
                            } finally {
                                activeClients.decrementAndGet()
                            }
                        }.start()
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            } catch (_: Exception) {
            } finally {
                running.set(false)
                try {
                    server?.close()
                } catch (_: Exception) {
                }
                server = null
            }
        }, "pinnacar-local-https").also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        running.set(false)
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        thread = null
    }

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 8_000
        val peer = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = readHeaders(input) ?: return respondText(socket, 400, "Bad Request")
            if (headerBytes.size > MAX_HEADER_BYTES) return respondText(socket, 431, "Headers Too Large")
            val headerText = headerBytes.toString(Charsets.UTF_8)
            val lines = headerText.split("\r\n", "\n")
            if (lines.isEmpty()) return respondText(socket, 400, "Bad Request")
            val parts = lines[0].split(' ')
            if (parts.size < 2) return respondText(socket, 400, "Bad Request")
            val method = parts[0]
            val path = parts[1].substringBefore('?').let { if (it == "/") "/index.html" else it }
            var contentLength = 0
            var authorization: String? = null
            var tsHeader: String? = null
            for (i in 1 until lines.size) {
                val h = lines[i]
                if (h.isEmpty()) break
                when {
                    h.startsWith("Content-Length:", ignoreCase = true) ->
                        contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                    h.startsWith("Authorization:", ignoreCase = true) ->
                        authorization = h.substringAfter(':').trim()
                    h.startsWith("${Crypto.LAN_TS_HEADER}:", ignoreCase = true) ->
                        tsHeader = h.substringAfter(':').trim()
                }
            }

            if (method == "GET") {
                return serveAsset(socket, path)
            }
            if (method != "POST" || path != "/pin") {
                return respondText(socket, 404, "Not Found")
            }

            if (!take(unauthHits, peer, UNAUTH_PER_MIN)) {
                return respondText(socket, 429, "Too Many Requests")
            }
            if (contentLength <= 0 || contentLength > Crypto.MAX_CIPHERTEXT_BYTES * 2) {
                return respondText(socket, 413, "Payload Too Large")
            }
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val body = String(bodyBytes, 0, read, Charsets.UTF_8).trim()
            if (body.isBlank()) return respondText(socket, 400, "Empty")

            val sig = Crypto.bearerToken(authorization)
            val ts = tsHeader?.toLongOrNull()
            if (sig == null || ts == null || !Crypto.lanVerify(aesKey, body, ts, sig)) {
                return respondText(socket, 401, "Unauthorized")
            }
            if (!authedGlobal.take(AUTHED_GLOBAL_PER_MIN) || !take(authedHits, peer, AUTHED_PER_IP_PER_MIN)) {
                return respondText(socket, 429, "Too Many Requests")
            }
            when (onCiphertext(body)) {
                IngestResult.REVOKED -> respondText(socket, 403, "revoked")
                IngestResult.BLOCKED -> respondText(socket, 403, "blocked")
                IngestResult.REJECTED -> respondText(socket, 403, "rejected")
                IngestResult.OK -> respondText(socket, 200, "acked")
                IngestResult.PONG -> respondText(socket, 200, "pong")
                IngestResult.PENDING -> respondText(socket, 200, "pending")
                IngestResult.PAIR_OK -> respondText(socket, 200, "pair-ok")
                IngestResult.DROPPED -> respondText(socket, 204, "")
            }
        } catch (_: Exception) {
            try {
                respondText(socket, 500, "Error")
            } catch (_: Exception) {
            }
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun serveAsset(socket: Socket, path: String) {
        val clean = path.trimStart('/').ifBlank { "index.html" }
        if (clean.contains("..") || clean.startsWith("/")) {
            return respondText(socket, 404, "Not Found")
        }
        if (clean == "ca.crt") {
            // Served by Relay via callback material — look up from companion holder
            val pem = caPemProvider?.invoke()
            if (pem == null) return respondText(socket, 404, "Not Found")
            return respondBytes(socket, 200, "application/x-x509-ca-cert", pem.toByteArray(Charsets.UTF_8))
        }
        val assetPath = "sender/$clean"
        val bytes = try {
            assets.open(assetPath).use { it.readBytes() }
        } catch (_: Exception) {
            return respondText(socket, 404, "Not Found")
        }
        respondBytes(socket, 200, contentType(clean), bytes)
    }

    private fun contentType(name: String): String = when {
        name.endsWith(".html") -> "text/html; charset=utf-8"
        name.endsWith(".js") -> "application/javascript; charset=utf-8"
        name.endsWith(".webmanifest") || name.endsWith(".json") -> "application/manifest+json"
        name.endsWith(".png") -> "image/png"
        name.endsWith(".crt") || name.endsWith(".pem") -> "application/x-x509-ca-cert"
        else -> "application/octet-stream"
    }

    private fun respondText(socket: Socket, code: Int, reason: String) {
        val body = if (code == 204) ByteArray(0) else reason.toByteArray(Charsets.UTF_8)
        respondBytes(socket, code, "text/plain; charset=utf-8", body, reason)
    }

    private fun respondBytes(
        socket: Socket,
        code: Int,
        type: String,
        body: ByteArray,
        reason: String = if (code == 204) "" else "OK"
    ) {
        val out: OutputStream = socket.getOutputStream()
        val status = if (reason.isBlank()) "OK" else reason
        val head = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        out.write(head)
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            when (state) {
                0 -> state = if (b == '\r'.code) 1 else 0
                1 -> state = if (b == '\n'.code) 2 else 0
                2 -> state = if (b == '\r'.code) 3 else 0
                3 -> return if (b == '\n'.code) buf.toByteArray() else null.also { state = 0 }
            }
        }
        return null
    }

    private fun take(map: ConcurrentHashMap<String, WindowCounter>, key: String, limit: Int): Boolean {
        trimMap(map)
        val c = map.getOrPut(key) { WindowCounter() }
        return c.take(limit)
    }

    private fun trimMap(map: ConcurrentHashMap<String, WindowCounter>) {
        if (map.size <= MAX_PEER_KEYS) return
        val victims = map.keys.take(map.size - MAX_PEER_KEYS + 16)
        victims.forEach { map.remove(it) }
    }

    private class WindowCounter {
        private var windowStart = System.currentTimeMillis()
        private var count = 0
        @Synchronized fun take(limit: Int): Boolean {
            val now = System.currentTimeMillis()
            if (now - windowStart >= 60_000L) {
                windowStart = now
                count = 0
            }
            if (count >= limit) return false
            count++
            return true
        }
    }

    companion object {
        private const val MAX_CONCURRENT = 4
        private const val MAX_HEADER_BYTES = 8_192
        private const val UNAUTH_PER_MIN = 30
        private const val AUTHED_PER_IP_PER_MIN = 8
        private const val AUTHED_GLOBAL_PER_MIN = 20
        private const val MAX_PEER_KEYS = 256

        @Volatile var caPemProvider: (() -> String?)? = null

        fun create(
            context: Context,
            port: Int,
            bindHost: String,
            material: LanCertFactory.Material,
            aesKey: ByteArray,
            onCiphertext: (String) -> IngestResult
        ): LocalPinServer {
            caPemProvider = { LanCertFactory.caPem(material.caCertDer) }
            return LocalPinServer(
                port = port,
                bindHost = bindHost,
                sslServerSocketFactory = material.sslServerSocketFactory,
                assets = context.assets,
                aesKey = aesKey,
                onCiphertext = onCiphertext
            )
        }
    }
}
