package opm.build

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Writes an unsigned, 4-byte-aligned APK and signs it (APK Signature Scheme v2) with apksig. */
object ApkPackager {
    class Entry(val name: String, val data: ByteArray, val compress: Boolean)

    private class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }

    fun writeUnsigned(entries: List<Entry>, out: File) {
        out.parentFile.mkdirs()
        val counting = CountingStream(out.outputStream().buffered())
        ZipOutputStream(counting).use { zip ->
            for (e in entries) {
                val ze = ZipEntry(e.name)
                ze.time = 315532800000L // 1980-01-01, reproducible
                if (e.compress) {
                    ze.method = ZipEntry.DEFLATED
                } else {
                    ze.method = ZipEntry.STORED
                    ze.size = e.data.size.toLong(); ze.compressedSize = e.data.size.toLong()
                    ze.crc = CRC32().apply { update(e.data) }.value
                    // Pad the local header extra field so the entry data starts on a 4-byte boundary
                    // (zipalign -p 4 equivalent; Android R+ requires it for resources.arsc).
                    zip.flush()
                    val headerStart = counting.count
                    val nameLen = e.name.toByteArray(Charsets.UTF_8).size
                    val dataStart = headerStart + 30 + nameLen
                    val pad = ((4 - (dataStart % 4)) % 4).toInt()
                    if (pad > 0) ze.extra = if (pad >= 4) ByteArray(pad) else ByteArray(pad + 4).also {
                        // A bare padding field must still be a well-formed extra block (id 0xD935, like zipalign).
                        it[0] = 0x35; it[1] = 0xD9.toByte(); it[2] = pad.toByte(); it[3] = 0
                    }
                }
                zip.putNextEntry(ze)
                zip.write(e.data)
                zip.closeEntry()
            }
        }
    }

    fun loadKey(keystore: File, password: String, alias: String): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("PKCS12")
        keystore.inputStream().use { ks.load(it, password.toCharArray()) }
        val key = ks.getKey(alias, password.toCharArray()) as PrivateKey
        val cert = ks.getCertificate(alias) as X509Certificate
        return key to cert
    }

    fun sign(unsigned: File, signed: File, key: PrivateKey, cert: X509Certificate, minSdk: Int) {
        val config = ApkSigner.SignerConfig.Builder("OPM", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(config))
            .setInputApk(unsigned).setOutputApk(signed)
            .setMinSdkVersion(minSdk)
            .setV1SigningEnabled(false).setV2SigningEnabled(true) // minSdk 35: v2 is required, v1 adds nothing
            .setCreatedBy("OPM build")
            .build().sign()
    }

    /** Returns a list of problems; empty means verified with v2 and all stored entries aligned. */
    fun verify(apk: File, minSdk: Int): List<String> {
        val problems = ArrayList<String>()
        val result = ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(minSdk).build().verify()
        if (!result.isVerified) problems += "signature: " + result.errors.joinToString()
        if (!result.isVerifiedUsingV2Scheme) problems += "not verified with APK Signature Scheme v2"
        problems += alignmentProblems(apk)
        return problems
    }

    fun alignmentProblems(apk: File): List<String> {
        val bytes = apk.readBytes()
        val problems = ArrayList<String>()
        ZipFile(apk).use { zf ->
            for (e in zf.entries()) {
                if (e.method != ZipEntry.STORED) continue
                // Find the local header by scanning central directory offsets is not exposed by ZipFile;
                // locate it by name instead (names are unique in our APK).
                val nameBytes = e.name.toByteArray()
                var off = 0
                while (true) {
                    off = indexOf(bytes, byteArrayOf(0x50, 0x4b, 0x03, 0x04), off)
                    if (off < 0) break
                    val nLen = (bytes[off + 26].toInt() and 0xff) or ((bytes[off + 27].toInt() and 0xff) shl 8)
                    val xLen = (bytes[off + 28].toInt() and 0xff) or ((bytes[off + 29].toInt() and 0xff) shl 8)
                    if (nLen == nameBytes.size && bytes.copyOfRange(off + 30, off + 30 + nLen).contentEquals(nameBytes)) {
                        val dataStart = off + 30 + nLen + xLen
                        if (dataStart % 4 != 0) problems += "${e.name} data at $dataStart not 4-byte aligned"
                        break
                    }
                    off += 4
                }
            }
        }
        return problems
    }

    private fun indexOf(h: ByteArray, n: ByteArray, from: Int): Int {
        outer@ for (i in from..h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }
}
