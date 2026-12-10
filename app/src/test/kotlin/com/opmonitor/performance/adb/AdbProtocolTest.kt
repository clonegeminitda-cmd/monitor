package com.opmonitor.performance.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate
import kotlin.concurrent.thread

open class AdbProtocolTest {
    /** TLS keying-material exporter used by both ends of the fake pairing (null = fixed bytes). */
    protected open fun export(ssl: SSLSocket, label: String, len: Int): ByteArray = ByteArray(len) { (it * 3).toByte() }

    companion object {
        val client: AdbIdentity by lazy { AdbIdentity.generate("opm@test") }
        val server: AdbIdentity by lazy { AdbIdentity.generate("adbd") }
    }

    private fun serverContext(): SSLContext {
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null)
        ks.setKeyEntry("k", server.privateKey, CharArray(0), arrayOf(server.certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(ks, CharArray(0))
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, arrayOf<TrustManager>(trustAll), null) }
    }

    private fun upgrade(sock: Socket): SSLSocket {
        val ssl = serverContext().socketFactory.createSocket(sock, null, sock.port, true) as SSLSocket
        ssl.useClientMode = false
        ssl.needClientAuth = true
        ssl.startHandshake()
        return ssl
    }

    @Test fun messageRoundTrip() {
        val m = AdbMessage(AdbMessage.A_WRTE, 3, 9, "hello".toByteArray())
        val d = AdbMessage.read(m.encode().inputStream())
        assertEquals(AdbMessage.A_WRTE, d.command); assertEquals(3, d.arg0); assertEquals(9, d.arg1)
        assertArrayEquals("hello".toByteArray(), d.payload)
    }

    @Test fun adbPublicKeyFormat() {
        val pk = client.adbPublicKey()
        val text = String(pk, Charsets.UTF_8)
        assertTrue(text.endsWith(" opm@test\u0000"))
        val raw = Base64.getDecoder().decode(text.substringBefore(' '))
        assertEquals(524, raw.size)
        val bb = java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, bb.int)
        val n0inv = bb.int.toLong() and 0xffffffffL
        val n0 = client.publicKey.modulus.toLong() and 0xffffffffL
        assertEquals(0xffffffffL, (n0inv * n0) and 0xffffffffL) // n0inv = -1/n mod 2^32
        assertEquals(65537, java.nio.ByteBuffer.wrap(raw, 520, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
    }

    @Test fun certificateIsSelfSignedV3() {
        val c = client.certificate
        assertEquals(3, c.version)
        c.verify(client.publicKey)
        assertEquals(client.publicKey, c.publicKey)
    }

    /** Fake adbd: CNXN -> STLS -> TLS (client cert required) -> CNXN -> serves one exec stream. */
    @Test fun connectOverTlsAndExec() {
        val ss = ServerSocket(0)
        val seenClientKey = AtomicReference<Any>()
        val seenService = AtomicReference<String>()
        val t = thread {
            ss.accept().use { s ->
                val cnxn = AdbMessage.read(DataInputStream(s.getInputStream()))
                assertEquals(AdbMessage.A_CNXN, cnxn.command)
                s.getOutputStream().write(AdbMessage(AdbMessage.A_STLS, AdbMessage.A_STLS_VERSION, 0).encode())
                val stls = AdbMessage.read(DataInputStream(s.getInputStream()))
                assertEquals(AdbMessage.A_STLS, stls.command)
                val ssl = upgrade(s)
                seenClientKey.set(ssl.session.peerCertificates[0].publicKey)
                val inp = DataInputStream(ssl.inputStream); val out = ssl.outputStream
                out.write(AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION, 4096, "device::ro.product.model=CPH2653;\u0000".toByteArray()).encode())
                val open = AdbMessage.read(inp)
                assertEquals(AdbMessage.A_OPEN, open.command)
                seenService.set(String(open.payload).trimEnd('\u0000'))
                out.write(AdbMessage(AdbMessage.A_OKAY, 77, open.arg0).encode())
                out.write(AdbMessage(AdbMessage.A_WRTE, 77, open.arg0, "cpu  1 2 3\n".toByteArray()).encode())
                assertEquals(AdbMessage.A_OKAY, AdbMessage.read(inp).command)
                out.write(AdbMessage(AdbMessage.A_WRTE, 77, open.arg0, "cpu0 4 5 6\n".toByteArray()).encode())
                assertEquals(AdbMessage.A_OKAY, AdbMessage.read(inp).command)
                out.write(AdbMessage(AdbMessage.A_CLSE, 77, open.arg0).encode())
                Thread.sleep(200)
            }
        }
        val conn = AdbConnection.connect("127.0.0.1", ss.localPort, client)
        assertTrue(conn.tls)
        assertTrue(conn.peerBanner.contains("CPH2653"))
        val out = conn.exec("cat /proc/stat")
        assertEquals("cpu  1 2 3\ncpu0 4 5 6\n", out)
        assertEquals("exec:cat /proc/stat", seenService.get())
        assertEquals(client.publicKey, seenClientKey.get())
        conn.close(); t.join(2000); ss.close()
    }

    /** Fake pairing server (adbd role) speaking the AOSP pairing_connection protocol. */
    private fun runPairing(serverCode: String, clientCode: String): Throwable? {
        val ss = ServerSocket(0)
        val serverError = AtomicReference<Throwable?>()
        val receivedKey = AtomicReference<ByteArray>()
        val t = thread {
            try {
                ss.accept().use { s ->
                    val ssl = upgrade(s)
                    val inp = DataInputStream(ssl.inputStream); val out = ssl.outputStream
                    val auth = PairingAuth(serverCode.toByteArray() + export(ssl, "adb-label\u0000", 64), isClient = false)
                    fun readPkt(): ByteArray { val h = ByteArray(6); inp.readFully(h); val n = java.nio.ByteBuffer.wrap(h, 2, 4).int; return ByteArray(n).also { inp.readFully(it) } }
                    val theirs = readPkt()
                    out.write(AdbPairingClient.header(0, auth.message.size) + auth.message)
                    check(auth.initCipher(theirs))
                    val info = auth.decrypt(readPkt())
                    if (info == null) { ssl.close(); return@use }
                    receivedKey.set(info)
                    val mine = auth.encrypt(AdbPairingClient.peerInfo("adbd-guid".toByteArray()))
                    out.write(AdbPairingClient.header(1, mine.size) + mine)
                    out.flush()
                    Thread.sleep(100)
                }
            } catch (e: Throwable) { serverError.set(e) }
        }
        val result = runCatching {
            AdbPairingClient("127.0.0.1", ss.localPort, clientCode, client) { sock, label, _, len ->
                assertEquals("adb-label\u0000", label); assertEquals(64, len); export(sock, label, len)
            }.pair()
        }
        t.join(3000); ss.close()
        if (result.isSuccess) {
            val k = receivedKey.get()!!
            assertEquals(8192, k.size); assertEquals(0, k[0].toInt())
            assertArrayEquals(client.adbPublicKey(), k.copyOfRange(1, 1 + client.adbPublicKey().size))
        }
        return result.exceptionOrNull()
    }

    @Test fun pairingSucceedsWithCorrectCode() {
        val e = runPairing("482913", "482913")
        if (e != null) { e.printStackTrace(); fail("pairing failed: $e") }
    }

    @Test fun pairingReportsWrongCode() {
        val e = runPairing("482913", "111111")
        assertTrue("expected WrongCodeException, got $e", e is AdbPairingClient.WrongCodeException)
    }
}
