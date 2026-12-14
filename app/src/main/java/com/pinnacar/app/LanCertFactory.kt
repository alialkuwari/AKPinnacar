package com.pinnacar.app

import android.content.Context
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/**
 * Per-install local CA + leaf with IP SAN for HU Local HTTPS.
 * CA stays stable across IP changes; leaf regenerates when [bindIp] changes.
 */
object LanCertFactory {
    private const val KS_PASS = "pinnacar-lan"
    private const val FILE_CA = "lan_ca.p12"
    private const val FILE_LEAF = "lan_leaf.p12"
    private const val PREF_LEAF_IP = "lan_leaf_ip"
    private const val CA_ALIAS = "ca"
    private const val LEAF_ALIAS = "leaf"
    private const val CA_DAYS = 3650
    private const val LEAF_DAYS = 825

    data class Material(
        val sslServerSocketFactory: SSLServerSocketFactory,
        val leafSpkiSha256Hex: String,
        val caCertDer: ByteArray,
        val bindIp: String
    )

    fun ensure(context: Context, bindIp: String): Material {
        val app = context.applicationContext
        val caPair = loadOrCreateCa(app)
        val leafIp = prefs(app).getString(PREF_LEAF_IP, null)
        val leaf = if (leafIp == bindIp) {
            loadLeaf(app) ?: createLeaf(app, caPair, bindIp)
        } else {
            createLeaf(app, caPair, bindIp)
        }
        val ctx = SSLContext.getInstance("TLS")
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(leaf.store, KS_PASS.toCharArray())
        ctx.init(kmf.keyManagers, null, SecureRandom())
        return Material(
            sslServerSocketFactory = ctx.serverSocketFactory,
            leafSpkiSha256Hex = spkiSha256Hex(leaf.cert),
            caCertDer = caPair.cert.encoded,
            bindIp = bindIp
        )
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        app.deleteFile(FILE_CA)
        app.deleteFile(FILE_LEAF)
        prefs(app).edit().remove(PREF_LEAF_IP).apply()
    }

    fun caPem(caDer: ByteArray): String {
        val b64 = Base64.encodeToString(caDer, Base64.DEFAULT).trim()
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("pinnacar_lan_tls", Context.MODE_PRIVATE)

    private data class CaMaterial(val key: PrivateKey, val cert: X509Certificate, val store: KeyStore)
    private data class LeafMaterial(val cert: X509Certificate, val store: KeyStore)

    private fun loadOrCreateCa(ctx: Context): CaMaterial {
        loadCa(ctx)?.let { return it }
        val kp = genRsa()
        val cert = MinimalX509.selfSigned(
            kp = kp,
            cn = "Pinnacar Local CA",
            notBefore = Date(System.currentTimeMillis() - 86_400_000L),
            notAfter = Date(System.currentTimeMillis() + CA_DAYS * 86_400_000L),
            isCa = true,
            sanIp = null
        )
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry(CA_ALIAS, kp.private, KS_PASS.toCharArray(), arrayOf(cert))
        ctx.openFileOutput(FILE_CA, Context.MODE_PRIVATE).use { store.store(it, KS_PASS.toCharArray()) }
        return CaMaterial(kp.private, cert, store)
    }

    private fun loadCa(ctx: Context): CaMaterial? {
        if (!ctx.getFileStreamPath(FILE_CA).exists()) return null
        return try {
            val store = KeyStore.getInstance("PKCS12")
            ctx.openFileInput(FILE_CA).use { store.load(it, KS_PASS.toCharArray()) }
            val key = store.getKey(CA_ALIAS, KS_PASS.toCharArray()) as PrivateKey
            val cert = store.getCertificate(CA_ALIAS) as X509Certificate
            CaMaterial(key, cert, store)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadLeaf(ctx: Context): LeafMaterial? {
        if (!ctx.getFileStreamPath(FILE_LEAF).exists()) return null
        return try {
            val store = KeyStore.getInstance("PKCS12")
            ctx.openFileInput(FILE_LEAF).use { store.load(it, KS_PASS.toCharArray()) }
            val cert = store.getCertificate(LEAF_ALIAS) as X509Certificate
            LeafMaterial(cert, store)
        } catch (_: Exception) {
            null
        }
    }

    private fun createLeaf(ctx: Context, ca: CaMaterial, bindIp: String): LeafMaterial {
        val kp = genRsa()
        val cert = MinimalX509.issuedBy(
            subjectKey = kp,
            issuerCert = ca.cert,
            issuerKey = ca.key,
            cn = "Pinnacar HU",
            notBefore = Date(System.currentTimeMillis() - 86_400_000L),
            notAfter = Date(System.currentTimeMillis() + LEAF_DAYS * 86_400_000L),
            isCa = false,
            sanIp = bindIp
        )
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry(LEAF_ALIAS, kp.private, KS_PASS.toCharArray(), arrayOf(cert, ca.cert))
        ctx.openFileOutput(FILE_LEAF, Context.MODE_PRIVATE).use { store.store(it, KS_PASS.toCharArray()) }
        prefs(ctx).edit().putString(PREF_LEAF_IP, bindIp).apply()
        return LeafMaterial(cert, store)
    }

    private fun genRsa(): KeyPair {
        val g = KeyPairGenerator.getInstance("RSA")
        g.initialize(2048, SecureRandom())
        return g.generateKeyPair()
    }

    fun spkiSha256Hex(cert: X509Certificate): String {
        val dig = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
        return dig.joinToString("") { "%02x".format(it) }
    }

    fun parseCaPemOrDer(bytes: ByteArray): X509Certificate {
        val text = bytes.toString(Charsets.UTF_8)
        val der = if (text.contains("BEGIN CERTIFICATE")) {
            val b64 = text
                .replace("-----BEGIN CERTIFICATE-----", "")
                .replace("-----END CERTIFICATE-----", "")
                .replace("\\s".toRegex(), "")
            Base64.decode(b64, Base64.DEFAULT)
        } else {
            bytes
        }
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }
}

/** Minimal X.509 v3 builder (RSA SHA-256) with optional IP SAN — no third-party crypto libs. */
internal object MinimalX509 {
    fun selfSigned(
        kp: KeyPair,
        cn: String,
        notBefore: Date,
        notAfter: Date,
        isCa: Boolean,
        sanIp: String?
    ): X509Certificate =
        issuedBy(kp, null, kp.private, cn, notBefore, notAfter, isCa, sanIp)

    fun issuedBy(
        subjectKey: KeyPair,
        issuerCert: X509Certificate?,
        issuerKey: PrivateKey,
        cn: String,
        notBefore: Date,
        notAfter: Date,
        isCa: Boolean,
        sanIp: String?
    ): X509Certificate {
        val issuerDn = issuerCert?.subjectX500Principal?.encoded
            ?: x500Cn(cn)
        val subjectDn = if (issuerCert == null) issuerDn else x500Cn(cn)
        val serial = BigInteger(64, SecureRandom())
        val tbs = tbsCertificate(
            serial = serial,
            issuerDn = issuerDn,
            subjectDn = subjectDn,
            notBefore = notBefore,
            notAfter = notAfter,
            publicKeyInfo = subjectKey.public.encoded,
            isCa = isCa,
            sanIp = sanIp
        )
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(issuerKey)
        sig.update(tbs)
        val signature = sig.sign()
        val certDer = sequence(
            tbs,
            sequence(oid(OID_SHA256_RSA), DerNull),
            bitString(signature)
        )
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private val OID_SHA256_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
    private val OID_CN = intArrayOf(2, 5, 4, 3)
    private val OID_BASIC_CONSTRAINTS = intArrayOf(2, 5, 29, 19)
    private val OID_SAN = intArrayOf(2, 5, 29, 17)
    private val DerNull = byteArrayOf(0x05, 0x00)

    private fun tbsCertificate(
        serial: BigInteger,
        issuerDn: ByteArray,
        subjectDn: ByteArray,
        notBefore: Date,
        notAfter: Date,
        publicKeyInfo: ByteArray,
        isCa: Boolean,
        sanIp: String?
    ): ByteArray {
        val version = explicit(0, integer(BigInteger.valueOf(2))) // v3
        val validity = sequence(utcTime(notBefore), utcTime(notAfter))
        val extensions = mutableListOf<ByteArray>()
        extensions += extension(OID_BASIC_CONSTRAINTS, critical = true, value = sequence(
            if (isCa) boolean(true) else boolean(false)
        ))
        if (!sanIp.isNullOrBlank()) {
            val ipBytes = sanIp.split('.').map { it.toInt().toByte() }.toByteArray()
            val generalName = context(7, ipBytes) // iPAddress
            extensions += extension(OID_SAN, critical = false, value = sequence(generalName))
        }
        val extBytes = explicit(3, sequence(*extensions.toTypedArray()))
        return sequence(
            version,
            integer(serial),
            sequence(oid(OID_SHA256_RSA), DerNull),
            issuerDn,
            validity,
            subjectDn,
            publicKeyInfo,
            extBytes
        )
    }

    private fun extension(oidInts: IntArray, critical: Boolean, value: ByteArray): ByteArray {
        val parts = mutableListOf(oid(oidInts))
        if (critical) parts += boolean(true)
        parts += octetString(value)
        return sequence(*parts.toTypedArray())
    }

    private fun x500Cn(cn: String): ByteArray {
        val attr = sequence(oid(OID_CN), utf8(cn))
        val set = Der.encode(0x31, attr) // SET
        return sequence(set)
    }

    private fun utcTime(d: Date): ByteArray {
        val sdf = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US)
        sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return Der.encode(0x17, sdf.format(d).toByteArray(Charsets.US_ASCII))
    }

    private fun integer(v: BigInteger): ByteArray {
        var bytes = v.toByteArray()
        return Der.encode(0x02, bytes)
    }

    private fun boolean(v: Boolean): ByteArray =
        Der.encode(0x01, byteArrayOf(if (v) 0xFF.toByte() else 0x00))

    private fun oid(parts: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (i in 2 until parts.size) writeBase128(out, parts[i])
        return Der.encode(0x06, out.toByteArray())
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: Int) {
        if (value < 128) {
            out.write(value)
            return
        }
        val stack = ArrayList<Int>()
        var v = value
        stack.add(v and 0x7F)
        v = v ushr 7
        while (v > 0) {
            stack.add(0x80 or (v and 0x7F))
            v = v ushr 7
        }
        for (i in stack.size - 1 downTo 0) out.write(stack[i])
    }

    private fun utf8(s: String): ByteArray =
        Der.encode(0x0C, s.toByteArray(Charsets.UTF_8))

    private fun octetString(data: ByteArray): ByteArray = Der.encode(0x04, data)

    private fun bitString(data: ByteArray): ByteArray {
        val body = ByteArray(data.size + 1)
        body[0] = 0
        System.arraycopy(data, 0, body, 1, data.size)
        return Der.encode(0x03, body)
    }

    private fun sequence(vararg parts: ByteArray): ByteArray {
        val bout = ByteArrayOutputStream()
        parts.forEach { bout.write(it) }
        return Der.encode(0x30, bout.toByteArray())
    }

    private fun explicit(tag: Int, content: ByteArray): ByteArray =
        Der.encode(0xA0 or tag, content)

    private fun context(tag: Int, content: ByteArray): ByteArray =
        Der.encode(0x80 or tag, content)
}

private object Der {
    fun encode(tag: Int, content: ByteArray): ByteArray {
        val len = length(content.size)
        val out = ByteArray(1 + len.size + content.size)
        out[0] = tag.toByte()
        System.arraycopy(len, 0, out, 1, len.size)
        System.arraycopy(content, 0, out, 1 + len.size, content.size)
        return out
    }

    private fun length(n: Int): ByteArray {
        if (n < 0x80) return byteArrayOf(n.toByte())
        if (n < 0x100) return byteArrayOf(0x81.toByte(), n.toByte())
        if (n < 0x10000) return byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        throw IllegalArgumentException("length too large")
    }
}
