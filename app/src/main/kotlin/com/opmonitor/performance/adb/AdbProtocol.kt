package com.opmonitor.performance.adb

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.net.ssl.SSLSocket

/** ADB transport message (system/core/adb/protocol.txt). */
class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = EMPTY) {
    companion object {
        val EMPTY = ByteArray(0)
        const val A_CNXN = 0x4e584e43
        const val A_AUTH = 0x48545541
        const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43
        const val A_WRTE = 0x45545257
        const val A_STLS = 0x534c5453
        const val A_VERSION = 0x01000000
        const val A_STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 256 * 1024
        const val AUTH_TOKEN = 1
        const val AUTH_SIGNATURE = 2
        const val AUTH_RSAPUBLICKEY = 3
        const val HEADER = 24

        fun checksum(b: ByteArray): Int { var s = 0; for (x in b) s += x.toInt() and 0xff; return s }

        fun read(input: InputStream): AdbMessage {
            val din = if (input is DataInputStream) input else DataInputStream(input)
            val h = ByteArray(HEADER)
            din.readFully(h)
            val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = bb.int; val a0 = bb.int; val a1 = bb.int; val len = bb.int; val crc = bb.int; val magic = bb.int
            if (magic != cmd.inv()) throw IOException("bad adb magic")
            if (len < 0 || len > 1024 * 1024) throw IOException("bad adb payload length $len")
            val data = if (len == 0) EMPTY else ByteArray(len).also { din.readFully(it) }
            // Peers using protocol version >= 0x01000001 send crc 0; only verify non-zero checksums.
            if (len > 0 && crc != 0 && crc != checksum(data)) throw IOException("bad adb checksum")
            return AdbMessage(cmd, a0, a1, data)
        }

        fun cmdName(c: Int): String = when (c) {
            A_CNXN -> "CNXN"; A_AUTH -> "AUTH"; A_OPEN -> "OPEN"; A_OKAY -> "OKAY"
            A_CLSE -> "CLSE"; A_WRTE -> "WRTE"; A_STLS -> "STLS"; else -> "0x" + Integer.toHexString(c)
        }
    }

    fun encode(): ByteArray = ByteBuffer.allocate(HEADER + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(command); putInt(arg0); putInt(arg1); putInt(payload.size)
        putInt(checksum(payload)); putInt(command.inv()); put(payload)
    }.array()

    override fun toString() = "${cmdName(command)}($arg0,$arg1,${payload.size}B)"
}

open class AdbException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * One ADB transport connection to adbd (wireless debugging TLS port or legacy tcp:5555),
 * multiplexing any number of short-lived service streams (exec:...).
 */
class AdbConnection private constructor(
    private val socket: Socket,
    private var input: DataInputStream,
    private var output: OutputStream,
) : AutoCloseable {
    private val nextLocalId = AtomicInteger(1)
    private val streams = ConcurrentHashMap<Int, Stream>()
    private val writeLock = Any()
    @Volatile var closed = false; private set
    @Volatile var closeReason: Throwable? = null; private set
    var onClosed: ((Throwable?) -> Unit)? = null
    var peerBanner: String = ""; private set
    var tls: Boolean = false; private set

    private inner class Stream(val localId: Int) {
        @Volatile var remoteId = 0
        val events = LinkedBlockingQueue<AdbMessage>()
    }

    companion object {
        /**
         * Connects and authenticates. With wireless debugging (Android 11+), adbd answers CNXN with
         * STLS; the TLS handshake presents [identity], which must have been paired before.
         */
        fun connect(host: String, port: Int, identity: AdbIdentity, timeoutMs: Int = 5000): AdbConnection {
            val sock = Socket()
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            sock.soTimeout = timeoutMs
            try {
                var input = DataInputStream(sock.getInputStream().buffered())
                var output: OutputStream = sock.getOutputStream()
                val banner = "host::features=shell_v2,cmd,stat_v2\u0000".toByteArray()
                output.write(AdbMessage(AdbMessage.A_CNXN, AdbMessage.A_VERSION, AdbMessage.MAX_PAYLOAD, banner).encode())
                output.flush()
                var msg = AdbMessage.read(input)
                var usedTls = false
                if (msg.command == AdbMessage.A_STLS) {
                    output.write(AdbMessage(AdbMessage.A_STLS, AdbMessage.A_STLS_VERSION, 0).encode())
                    output.flush()
                    val ssl = identity.sslContext().socketFactory.createSocket(sock, host, port, true) as SSLSocket
                    ssl.useClientMode = true
                    ssl.startHandshake()
                    input = DataInputStream(ssl.inputStream.buffered())
                    output = ssl.outputStream
                    usedTls = true
                    msg = AdbMessage.read(input)
                } else if (msg.command == AdbMessage.A_AUTH) {
                    // Legacy (adb tcpip) authentication: sign the token, else offer our public key.
                    if (msg.arg0 != AdbMessage.AUTH_TOKEN) throw AdbException("unexpected AUTH type ${msg.arg0}")
                    output.write(AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_SIGNATURE, 0, signToken(identity, msg.payload)).encode())
                    output.flush()
                    msg = AdbMessage.read(input)
                    if (msg.command == AdbMessage.A_AUTH) {
                        output.write(AdbMessage(AdbMessage.A_AUTH, AdbMessage.AUTH_RSAPUBLICKEY, 0, identity.adbPublicKey()).encode())
                        output.flush()
                        sock.soTimeout = 60_000 // user must accept the "Allow USB debugging?" dialog
                        msg = AdbMessage.read(input)
                    }
                }
                if (msg.command != AdbMessage.A_CNXN) throw AdbException("handshake failed: got ${AdbMessage.cmdName(msg.command)}")
                sock.soTimeout = 0
                return AdbConnection(sock, input, output).also {
                    it.peerBanner = String(msg.payload).trimEnd('\u0000')
                    it.tls = usedTls
                    it.startReader()
                }
            } catch (e: Exception) {
                runCatching { sock.close() }
                throw if (e is IOException) e else AdbException(e.message ?: e.toString(), e)
            }
        }

        private val SHA1_DIGEST_INFO = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        /** adbd signs/verifies the 20-byte token as a pre-hashed SHA-1 PKCS#1 v1.5 signature. */
        fun signToken(identity: AdbIdentity, token: ByteArray): ByteArray {
            val c = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            c.init(Cipher.ENCRYPT_MODE, identity.privateKey)
            return c.doFinal(SHA1_DIGEST_INFO + token)
        }
    }

    private fun startReader() {
        val t = Thread({
            try {
                while (!closed) {
                    val m = AdbMessage.read(input)
                    val s = streams[m.arg1]
                    when (m.command) {
                        AdbMessage.A_OKAY -> if (s != null) { if (s.remoteId == 0) s.remoteId = m.arg0; s.events.put(m) }
                        AdbMessage.A_WRTE -> {
                            if (s != null) {
                                s.events.put(m)
                                send(AdbMessage(AdbMessage.A_OKAY, s.localId, m.arg0))
                            }
                        }
                        AdbMessage.A_CLSE -> if (s != null) s.events.put(m)
                        else -> {}
                    }
                }
            } catch (e: Throwable) {
                if (!closed) shutdown(e)
            }
        }, "adb-reader")
        t.isDaemon = true
        t.start()
    }

    private fun send(m: AdbMessage) {
        synchronized(writeLock) {
            output.write(m.encode())
            output.flush()
        }
    }

    /**
     * Runs a service (normally "exec:<command>") and returns everything it wrote.
     * Throws [AdbException] on failure or when [timeoutMs] elapses.
     */
    fun execService(service: String, timeoutMs: Long = 10_000, maxBytes: Int = 4 * 1024 * 1024): ByteArray {
        if (closed) throw AdbException("connection closed", closeReason)
        val id = nextLocalId.getAndIncrement()
        val s = Stream(id)
        streams[id] = s
        val out = java.io.ByteArrayOutputStream()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            send(AdbMessage(AdbMessage.A_OPEN, id, 0, (service + "\u0000").toByteArray()))
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw AdbException("timeout: $service")
                val m = s.events.poll(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(500)), TimeUnit.NANOSECONDS)
                if (m == null) { if (closed) throw AdbException("connection closed", closeReason); continue }
                when (m.command) {
                    AdbMessage.A_OKAY -> {}
                    AdbMessage.A_WRTE -> { if (out.size() + m.payload.size <= maxBytes) out.write(m.payload) }
                    AdbMessage.A_CLSE -> {
                        if (s.remoteId == 0 && out.size() == 0) throw AdbException("service refused: $service")
                        return out.toByteArray()
                    }
                }
            }
        } finally {
            streams.remove(id)
            if (s.remoteId != 0 && !closed) runCatching { send(AdbMessage(AdbMessage.A_CLSE, id, s.remoteId)) }
        }
    }

    fun exec(command: String, timeoutMs: Long = 10_000): String =
        String(execService("exec:$command", timeoutMs), Charsets.UTF_8)

    private fun shutdown(reason: Throwable?) {
        if (closed) return
        closed = true
        closeReason = reason
        runCatching { socket.close() }
        onClosed?.invoke(reason)
    }

    override fun close() = shutdown(null)
}

/**
 * Wireless-debugging pairing client ("Pair device with pairing code").
 * Port of AOSP adb pairing_connection: TLS 1.3 -> exported keying material is appended to
 * the 6-digit code to form the SPAKE2 password -> exchange encrypted PeerInfo (our public key).
 *
 * [exportKeyingMaterial] is android.net.ssl.SSLSockets.exportKeyingMaterial on the device.
 */
class AdbPairingClient(
    private val host: String,
    private val port: Int,
    private val pairingCode: String,
    private val identity: AdbIdentity,
    private val exportKeyingMaterial: (SSLSocket, String, ByteArray?, Int) -> ByteArray,
) {
    companion object {
        private const val EXPORTED_KEY_LABEL = "adb-label\u0000"
        private const val EXPORTED_KEY_SIZE = 64
        private const val MAX_PEER_INFO = 8192
        private const val HEADER_VERSION: Byte = 1
        private const val TYPE_SPAKE2: Byte = 0
        private const val TYPE_PEER_INFO: Byte = 1
        private const val PEER_INFO_RSA_PUB_KEY: Byte = 0

        fun header(type: Byte, size: Int): ByteArray =
            ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).put(HEADER_VERSION).put(type).putInt(size).array()

        fun peerInfo(publicKey: ByteArray): ByteArray {
            val b = ByteArray(MAX_PEER_INFO)
            b[0] = PEER_INFO_RSA_PUB_KEY
            System.arraycopy(publicKey, 0, b, 1, minOf(publicKey.size, MAX_PEER_INFO - 1))
            return b
        }
    }

    class WrongCodeException : AdbException("Mã ghép nối không đúng")

    fun pair(timeoutMs: Int = 10_000) {
        val sock = Socket()
        sock.tcpNoDelay = true
        sock.connect(InetSocketAddress(host, port), timeoutMs)
        sock.soTimeout = timeoutMs
        sock.use {
            val ssl = identity.sslContext().socketFactory.createSocket(sock, host, port, true) as SSLSocket
            ssl.useClientMode = true
            ssl.startHandshake()
            val input = DataInputStream(ssl.inputStream)
            val output = ssl.outputStream
            val material = exportKeyingMaterial(ssl, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
            val auth = PairingAuth(pairingCode.toByteArray(Charsets.UTF_8) + material)

            output.write(header(TYPE_SPAKE2, auth.message.size) + auth.message); output.flush()
            val theirMsg = readPacket(input, TYPE_SPAKE2)
            if (!auth.initCipher(theirMsg)) throw WrongCodeException()

            val enc = auth.encrypt(peerInfo(identity.adbPublicKey()))
            output.write(header(TYPE_PEER_INFO, enc.size) + enc); output.flush()
            val theirInfo = try { readPacket(input, TYPE_PEER_INFO) } catch (e: IOException) {
                // adbd drops the connection when it cannot decrypt our PeerInfo (wrong code).
                if (e is AdbException) throw e
                throw WrongCodeException()
            }
            val plain = auth.decrypt(theirInfo) ?: throw WrongCodeException()
            if (plain.size != MAX_PEER_INFO) throw AdbException("unexpected PeerInfo size ${plain.size}")
            runCatching { ssl.close() }
        }
    }

    private fun readPacket(input: DataInputStream, expectedType: Byte): ByteArray {
        val h = ByteArray(6)
        input.readFully(h)
        val bb = ByteBuffer.wrap(h).order(ByteOrder.BIG_ENDIAN)
        val version = bb.get(); val type = bb.get(); val size = bb.int
        if (version != HEADER_VERSION) throw AdbException("pairing header version $version")
        if (type != expectedType) throw AdbException("unexpected pairing packet type $type")
        if (size <= 0 || size > MAX_PEER_INFO * 2) throw AdbException("bad pairing payload size $size")
        return ByteArray(size).also { input.readFully(it) }
    }
}
