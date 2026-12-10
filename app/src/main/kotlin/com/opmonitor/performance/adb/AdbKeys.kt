package com.opmonitor.performance.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * The RSA-2048 identity this app presents to adbd (same role as ~/.android/adbkey on a PC).
 * Created once, stored as PKCS#8 in app-private storage, registered with adbd by pairing.
 */
class AdbIdentity private constructor(val privateKey: RSAPrivateCrtKey, val name: String) {
    val publicKey: RSAPublicKey = KeyFactory.getInstance("RSA")
        .generatePublic(RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent)) as RSAPublicKey
    val certificate: X509Certificate by lazy { SelfSignedCert.create(privateKey, publicKey) }

    val pkcs8: ByteArray get() = privateKey.encoded

    companion object {
        fun generate(name: String, random: SecureRandom = SecureRandom()): AdbIdentity {
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), random)
            return AdbIdentity(gen.generateKeyPair().private as RSAPrivateCrtKey, name)
        }

        fun fromPkcs8(bytes: ByteArray, name: String): AdbIdentity =
            AdbIdentity(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes)) as RSAPrivateCrtKey, name)
    }

    /**
     * Android's adb public key format (system/core/libcrypto_utils android_pubkey.cpp):
     * base64(RSAPublicKey struct, little-endian words) + " " + name + NUL.
     */
    fun adbPublicKey(): ByteArray {
        val words = 2048 / 32
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n = publicKey.modulus
        val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32)
        val rr = BigInteger.ONE.shiftLeft(2048).modPow(BigInteger.valueOf(2), n)
        val buf = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(words)
        buf.putInt(n0inv.toLong().toInt())
        fun putLe(v: BigInteger) {
            var t = v
            repeat(words) { buf.putInt(t.mod(r32).toLong().toInt()); t = t.shiftRight(32) }
        }
        putLe(n); putLe(rr)
        buf.putInt(publicKey.publicExponent.toInt())
        val b64 = Base64.getEncoder().encode(buf.array())
        return b64 + " $name\u0000".toByteArray(Charsets.UTF_8)
    }

    /** TLS 1.3 context presenting this identity; adbd's self-signed certificate is accepted. */
    fun sslContext(): SSLContext {
        val km = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
                if (keyType == null || keyType.any { it == "RSA" }) "adb" else null
            override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = "adb"
            override fun getCertificateChain(alias: String?) = arrayOf(certificate)
            override fun getPrivateKey(alias: String?): PrivateKey = privateKey
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("adb")
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        }
        // adbd presents a self-signed certificate; the peer is authenticated by the SPAKE2 pairing
        // (pairing) or by adbd checking our key against its list of paired keys (connect).
        val tm = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = Tls.context()
        ctx.init(arrayOf<KeyManager>(km), arrayOf(tm), SecureRandom())
        return ctx
    }
}

/** Minimal DER writer producing a self-signed X.509 v3 certificate (CN=00, like adb). */
object SelfSignedCert {
    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> { out.write(0x81); out.write(len) }
            len < 0x10000 -> { out.write(0x82); out.write(len ushr 8); out.write(len and 0xff) }
            else -> { out.write(0x83); out.write(len ushr 16); out.write((len ushr 8) and 0xff); out.write(len and 0xff) }
        }
        out.write(content)
        return out.toByteArray()
    }
    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
    private val SHA256_RSA = byteArrayOf(0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)
    private val NULL = byteArrayOf(0x05, 0x00)
    private val CN = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)

    fun create(priv: PrivateKey, pub: RSAPublicKey): X509Certificate {
        val algId = seq(SHA256_RSA, NULL)
        val name = seq(tlv(0x31, seq(CN, tlv(0x0c, "00".toByteArray()))))
        val validity = seq(tlv(0x17, "700101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray()))
        val version = tlv(0xa0, int(BigInteger.valueOf(2)))
        val tbs = seq(version, int(BigInteger.ONE), algId, name, validity, name, pub.encoded)
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(tbs) }.sign()
        val cert = seq(tbs, algId, tlv(0x03, byteArrayOf(0) + sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert)) as X509Certificate
    }
}
