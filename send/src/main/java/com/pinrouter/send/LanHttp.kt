package com.pinrouter.send

import java.net.URI
import java.net.URL

/**
 * Local delivery must stay on private LAN HTTP. Platform NSC cannot express CIDR
 * allowlists, so these checks are enforced in app code.
 */
object LanHttp {
    fun isPrivateIpv4(host: String): Boolean {
        val p = host.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        if (p[0] == 10) return true
        if (p[0] == 172 && p[1] in 16..31) return true
        if (p[0] == 192 && p[1] == 168) return true
        if (p[0] == 169 && p[1] == 254) return true
        return false
    }

    fun isAllowedLocalBase(url: String): Boolean {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return false
        return try {
            val u = URL(trimmed)
            if (!u.protocol.equals("http", ignoreCase = true)) return false
            val host = u.host?.trim().orEmpty()
            if (host.isEmpty()) return false
            if (host.equals("localhost", ignoreCase = true)) return true
            if (host == "127.0.0.1" || host == "10.0.2.2") return true // loopback / emulator host
            isPrivateIpv4(host)
        } catch (_: Exception) {
            false
        }
    }

    fun isHttpsRelay(server: String): Boolean {
        return try {
            val u = URI(server.trim())
            u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }
}
