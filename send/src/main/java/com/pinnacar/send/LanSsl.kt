package com.pinnacar.send

import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Pin HU leaf SPKI SHA-256 (hex) for Local HTTPS. */
object LanSsl {
    fun applyPin(conn: HttpsURLConnection, pinHex: String) {
        val expected = pinHex.trim().lowercase()
        if (expected.length != 64) throw IllegalArgumentException("bad_pin")
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw javax.net.ssl.SSLException("empty chain")
                val spki = MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded)
                val hex = spki.joinToString("") { "%02x".format(it) }
                if (hex != expected) throw javax.net.ssl.SSLException("pin mismatch")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(tm), java.security.SecureRandom())
        conn.sslSocketFactory = ctx.socketFactory
        conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
    }
}
