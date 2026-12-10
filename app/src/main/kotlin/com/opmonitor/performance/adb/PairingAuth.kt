package com.opmonitor.performance.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of AOSP adb's pairing_auth (pairing_auth.cpp + aes_128_gcm.cpp):
 * SPAKE2 key exchange, then HKDF-SHA256 -> AES-128-GCM with a per-direction 64-bit
 * little-endian sequence number in the first 8 bytes of a 12-byte nonce.
 */
class PairingAuth(password: ByteArray, isClient: Boolean = true, privateSeed: ByteArray? = null) {
    companion object {
        val CLIENT_NAME = "adb pair client\u0000".toByteArray(Charsets.US_ASCII)
        val SERVER_NAME = "adb pair server\u0000".toByteArray(Charsets.US_ASCII)
        private val HKDF_INFO = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII)

        fun hkdfSha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(if (salt == null || salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
            val prk = mac.doFinal(ikm)
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            val out = ByteArray(length)
            var t = ByteArray(0); var pos = 0; var counter = 1
            while (pos < length) {
                mac.update(t); mac.update(info); mac.update(counter.toByte())
                t = mac.doFinal()
                val n = minOf(t.size, length - pos)
                System.arraycopy(t, 0, out, pos, n)
                pos += n; counter++
            }
            return out
        }
    }

    private val spake = if (isClient) Spake2(true, CLIENT_NAME, SERVER_NAME, privateSeed = privateSeed)
    else Spake2(false, SERVER_NAME, CLIENT_NAME, privateSeed = privateSeed)

    val message: ByteArray = spake.generateMessage(password)
    private var key: SecretKeySpec? = null
    private var encSeq = 0L
    private var decSeq = 0L

    /** Processes the peer's SPAKE2 message; false means it was not a valid point. */
    fun initCipher(theirMessage: ByteArray): Boolean {
        val material = spake.processMessage(theirMessage) ?: return false
        key = SecretKeySpec(hkdfSha256(material, null, HKDF_INFO, 16), "AES")
        return true
    }

    private fun nonce(seq: Long): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(seq).array()

    fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key ?: error("cipher not initialised"), GCMParameterSpec(128, nonce(encSeq)))
        val out = c.doFinal(plain)
        encSeq++
        return out
    }

    /** Returns null when authentication fails (wrong pairing code). */
    fun decrypt(cipherText: ByteArray): ByteArray? {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key ?: error("cipher not initialised"), GCMParameterSpec(128, nonce(decSeq)))
        return try {
            c.doFinal(cipherText).also { decSeq++ }
        } catch (e: javax.crypto.AEADBadTagException) {
            null
        }
    }
}
