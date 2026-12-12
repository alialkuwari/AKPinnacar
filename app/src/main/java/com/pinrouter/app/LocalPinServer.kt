package com.pinrouter.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tiny JDK HTTP listener: POST /pin with text/plain Base64 ciphertext body.
 * Binds to a private LAN address (not 0.0.0.0) and caps concurrent handlers.
 */
class LocalPinServer(
    private val port: Int,
    private val bindHost: String,
    private val onCiphertext: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val activeClients = AtomicInteger(0)
    @Volatile private var server: ServerSocket? = null
    @Volatile private var thread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread({
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName(bindHost), port))
                server = ss
                while (running.get()) {
                    try {
                        val socket = ss.accept()
                        if (activeClients.get() >= MAX_CONCURRENT) {
                            try {
                                respond(socket, 503, "Busy")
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
                // bind failure — caller can retry on next mode change
            } finally {
                running.set(false)
                try {
                    server?.close()
                } catch (_: Exception) {
                }
                server = null
            }
        }, "pinrouter-local-http").also { it.isDaemon = true; it.start() }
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
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return respond(socket, 400, "Bad Request")
            val parts = requestLine.split(' ')
            if (parts.size < 2) return respond(socket, 400, "Bad Request")
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            var contentLength = 0
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }
            if (method != "POST" || path != "/pin") {
                return respond(socket, 404, "Not Found")
            }
            if (contentLength <= 0 || contentLength > Crypto.MAX_CIPHERTEXT_BYTES * 2) {
                return respond(socket, 413, "Payload Too Large")
            }
            val buf = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(buf, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val body = String(buf, 0, read).trim()
            if (body.isBlank()) return respond(socket, 400, "Empty")
            onCiphertext(body)
            respond(socket, 204, "")
        } catch (_: Exception) {
            try {
                respond(socket, 500, "Error")
            } catch (_: Exception) {
            }
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun respond(socket: Socket, code: Int, reason: String) {
        val out = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
        val body = if (code == 204) "" else reason
        out.write("HTTP/1.1 $code ${if (reason.isBlank()) "OK" else reason}\r\n")
        out.write("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
        out.write("Connection: close\r\n\r\n")
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    companion object {
        private const val MAX_CONCURRENT = 4
    }
}
