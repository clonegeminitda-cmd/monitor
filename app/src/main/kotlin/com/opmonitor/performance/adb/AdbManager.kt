package com.opmonitor.performance.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Prefs
import java.io.File
import java.net.NetworkInterface
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Owns the app's ADB identity and its connection to this phone's own adbd over Wireless
 * debugging (127.0.0.1). Shell-uid access obtained this way is NOT root: it can read what the
 * `shell` SELinux domain may read (dumpsys, /proc/stat, some sysfs nodes) and nothing more.
 */
class AdbManager(private val ctx: Context, private val prefs: Prefs) {
    enum class State(val vi: String) {
        NOT_PAIRED("Chưa ghép nối"),
        DISCONNECTED("Chưa kết nối"),
        SEARCHING("Đang tìm cổng gỡ lỗi không dây…"),
        CONNECTING("Đang kết nối…"),
        CONNECTED("Đã kết nối"),
        PAIRING("Đang ghép nối…"),
        ERROR("Lỗi kết nối"),
    }

    data class Status(val state: State, val detail: String = "")

    @Volatile var status = Status(if (prefs.paired) State.DISCONNECTED else State.NOT_PAIRED); private set
    @Volatile private var conn: AdbConnection? = null
    private val listeners = ArrayList<(Status) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "opm-adb").apply { isDaemon = true } }
    /**
     * Executor for NsdManager callbacks. It must live as long as the app: NsdManager keeps
     * delivering callbacks (e.g. onServiceInfoCallbackUnregistered) after we unregister, and an
     * executor that was shut down would make NsdManager throw RejectedExecutionException on its
     * own thread, which crashes the app.
     */
    private val nsdExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "opm-nsd").apply { isDaemon = true } }

    /** 1.0.33: how root is reached, if at all (see [RootShell]). */
    enum class Root(val vi: String) { NONE("quyền shell"), VIA_SHELL("quyền root qua gỡ lỗi không dây"), DIRECT("quyền root, không cần gỡ lỗi không dây") }
    @Volatile var root = Root.NONE; private set
    @Volatile private var rootRefusedNs = 0L

    val connected get() = root == Root.DIRECT || conn?.closed == false

    fun addListener(l: (Status) -> Unit) { synchronized(listeners) { if (l !in listeners) listeners += l }; main.post { l(status) } }
    fun removeListener(l: (Status) -> Unit) { synchronized(listeners) { listeners -= l } }

    private fun set(state: State, detail: String = "") {
        status = Status(state, detail)
        DiagLog.i("adb", state.name + if (detail.isNotEmpty()) ": $detail" else "")
        val ls = synchronized(listeners) { listeners.toList() }
        main.post { ls.forEach { it(status) } }
    }

    // ---- identity ---------------------------------------------------------------------------

    val identity: AdbIdentity by lazy { loadOrCreateIdentity() }

    private fun loadOrCreateIdentity(): AdbIdentity {
        val name = "opm@" + Build.MODEL.replace(' ', '_')
        val file = File(ctx.noBackupFilesDir, "adbkey.enc")
        if (file.exists()) {
            runCatching { return AdbIdentity.fromPkcs8(unwrap(file.readBytes()), name) }
                .onFailure { DiagLog.e("adb", "Không đọc được khóa ADB đã lưu, tạo khóa mới", it) }
        }
        val id = AdbIdentity.generate(name)
        file.writeBytes(wrap(id.pkcs8))
        return id
    }

    /** The RSA key is stored encrypted with an AES key that never leaves the Android Keystore. */
    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("opm_adbkey_wrap", null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder("opm_adbkey_wrap", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    private fun wrap(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, keystoreKey())
        return c.iv + c.doFinal(plain)
    }

    private fun unwrap(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    // ---- mDNS discovery of the wireless-debugging ports on this device -------------------------

    private fun localAddresses(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress?.substringBefore('%') }.toSet()
    }.getOrDefault(emptySet())

    /** Finds the port of this phone's own adbd service of [type]; null after [timeoutMs]. */
    fun discoverPort(type: String, timeoutMs: Long): Int? {
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return null
        val latch = CountDownLatch(1)
        var found: Int? = null
        val mine = localAddresses()
        // Only accept the service advertised by THIS phone (other devices on the LAN may advertise too).
        fun offer(name: String, hosts: List<String>, port: Int) {
            DiagLog.i("mdns", "$type $name -> ${hosts.joinToString()}:$port")
            if (port > 0 && hosts.any { it in mine }) { found = port; latch.countDown() }
        }
        val resolver: MdnsResolver = if (com.opmonitor.performance.core.Compat.sdk >= 34) Api34Resolver(nsd, nsdExecutor, ::offer) else LegacyResolver(nsd, ::offer)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { DiagLog.i("mdns", "start failed $e"); latch.countDown() }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) { runCatching { resolver.resolve(info) }.onFailure { DiagLog.e("mdns", "resolve", it) } }
        }
        return try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            found
        } catch (t: Throwable) {
            DiagLog.e("mdns", "Tìm cổng $type lỗi", t); found
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
            runCatching { resolver.close() }
        }
    }

    private interface MdnsResolver { fun resolve(info: NsdServiceInfo); fun close() }

    /** Android 14+: one callback per service, no limit on parallel lookups. */
    private class Api34Resolver(private val nsd: NsdManager, private val executor: java.util.concurrent.Executor,
                                private val offer: (String, List<String>, Int) -> Unit) : MdnsResolver {
        private val callbacks = ArrayList<NsdManager.ServiceInfoCallback>()
        override fun resolve(info: NsdServiceInfo) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(e: Int) {}
                override fun onServiceLost() {}
                override fun onServiceInfoCallbackUnregistered() {}
                override fun onServiceUpdated(si: NsdServiceInfo) {
                    try { offer(si.serviceName, si.hostAddresses.mapNotNull { it.hostAddress?.substringBefore('%') }, si.port) }
                    catch (t: Throwable) { DiagLog.e("mdns", "callback", t) }
                }
            }
            synchronized(callbacks) { callbacks += cb }
            nsd.registerServiceInfoCallback(info, executor, cb)
        }
        override fun close() { synchronized(callbacks) { callbacks.forEach { cb -> runCatching { nsd.unregisterServiceInfoCallback(cb) } } } }
    }

    /**
     * Android 11–13: `resolveService`, which the system runs one at a time (a second request fails
     * with FAILURE_ALREADY_ACTIVE), so services wait in a queue and a busy failure is retried.
     */
    @Suppress("DEPRECATION")
    private class LegacyResolver(private val nsd: NsdManager, private val offer: (String, List<String>, Int) -> Unit) : MdnsResolver {
        private val queue = java.util.ArrayDeque<Pair<NsdServiceInfo, Int>>()
        private var busy = false
        @Volatile private var closed = false
        override fun resolve(info: NsdServiceInfo) { synchronized(queue) { queue += info to 0 }; next() }
        override fun close() { closed = true; synchronized(queue) { queue.clear() } }
        private fun next() {
            val (info, tries) = synchronized(queue) { if (busy || closed) return; queue.poll()?.also { busy = true } ?: return }
            fun done() { synchronized(queue) { busy = false }; next() }
            runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) {
                        if (e == NsdManager.FAILURE_ALREADY_ACTIVE && tries < 5 && !closed) {
                            Thread.sleep(150); synchronized(queue) { queue += info to tries + 1 }
                        } else DiagLog.i("mdns", "resolve ${i.serviceName} failed $e")
                        done()
                    }
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        try { offer(si.serviceName, listOfNotNull(si.host?.hostAddress?.substringBefore('%')), si.port) }
                        catch (t: Throwable) { DiagLog.e("mdns", "callback", t) }
                        done()
                    }
                })
            }.onFailure { DiagLog.e("mdns", "resolveService", it); done() }
        }
    }

    // ---- pairing & connection ---------------------------------------------------------------

    /** Pairs with "Pair device with pairing code". [port] null = discover it via mDNS. Blocking. */
    fun pairBlocking(code: String, port: Int?): Result<Unit> {
        val clean = code.filter { it.isDigit() }
        if (clean.length != 6) return Result.failure(IllegalArgumentException("Mã ghép nối phải gồm 6 chữ số"))
        set(State.PAIRING)
        val p = port ?: discoverPort("_adb-tls-pairing._tcp", 12_000)
        if (p == null) {
            set(if (prefs.paired) State.DISCONNECTED else State.NOT_PAIRED, "Không tìm thấy cổng ghép nối")
            return Result.failure(AdbException("Không tìm thấy cổng ghép nối. Hãy mở hộp thoại \"Ghép nối thiết bị bằng mã\" trong Gỡ lỗi không dây rồi thử lại, hoặc nhập cổng thủ công."))
        }
        return runCatching {
            AdbPairingClient("127.0.0.1", p, clean, identity) { s, label, context, len ->
                Tls.exportKeyingMaterial(s, label, context, len)
            }.pair()
            prefs.paired = true
            DiagLog.i("adb", "Ghép nối thành công qua cổng $p")
        }.onFailure {
            DiagLog.e("adb", "Ghép nối thất bại", it)
            set(if (prefs.paired) State.DISCONNECTED else State.NOT_PAIRED, it.message ?: "")
        }.onSuccess { set(State.DISCONNECTED, "Đã ghép nối, đang kết nối…"); connectAsync() }
    }

    fun connectAsync(manualPort: Int? = null) = worker.execute { connectBlocking(manualPort) }

    /** Connects to the wireless-debugging TLS port of this phone. Safe to call repeatedly. */
    @Synchronized fun connectBlocking(manualPort: Int? = null): Boolean {
        if (connected) return true
        if (manualPort == null && tryRootDirect()) return true
        if (!prefs.paired && manualPort == null) { set(State.NOT_PAIRED); return false }
        val candidates = LinkedHashSet<Int>()
        manualPort?.let { candidates += it }
        prefs.lastConnectPort.takeIf { it > 0 }?.let { candidates += it }
        for (port in candidates) if (tryConnect(port)) return true
        set(State.SEARCHING)
        val p = discoverPort("_adb-tls-connect._tcp", 6_000)
        if (p == null) {
            set(State.DISCONNECTED, "Không thấy cổng. Hãy bật Gỡ lỗi không dây (cần Wi-Fi).")
            return false
        }
        return tryConnect(p)
    }

    private fun tryConnect(port: Int): Boolean {
        set(State.CONNECTING, "cổng $port")
        return try {
            val c = AdbConnection.connect("127.0.0.1", port, identity, timeoutMs = 4000)
            val id = c.exec(PrivilegedShell.ID, 5000)
            if (!id.contains("uid=2000")) DiagLog.i("adb", "Cảnh báo: không phải uid shell: $id")
            c.onClosed = { reason ->
                if (conn === c) { conn = null; root = Root.NONE; set(State.DISCONNECTED, "Mất kết nối" + (reason?.message?.let { ": $it" } ?: "")) }
            }
            // 1.0.33: on a rooted phone the shell hands every command to su
            root = if (prefs.useRoot && RootShell.isRoot(runCatching { c.exec(RootShell.SHELL_PROBE, 5000) }.getOrDefault(""))) Root.VIA_SHELL else Root.NONE
            conn = c
            prefs.lastConnectPort = port
            set(State.CONNECTED, root.vi + " · " + if (c.tls) "TLS · cổng $port" else "cổng $port")
            true
        } catch (e: Throwable) {
            DiagLog.e("adb", "Kết nối cổng $port thất bại", e)
            val notPairedHint = e.message?.contains("certificate", true) == true || e is javax.net.ssl.SSLException
            set(State.ERROR, if (notPairedHint) "adbd từ chối khóa của app (cần ghép nối lại?)" else (e.message ?: e.toString()))
            false
        }
    }

    /** Runs one whitelisted command (see [PrivilegedShell]); throws if not connected. */
    fun exec(command: String, timeoutMs: Long = 8_000): String {
        if (root == Root.DIRECT) return RootShell.run(command, timeoutMs)
        val c = conn ?: throw AdbException("Chưa kết nối gỡ lỗi không dây")
        return c.exec(if (root == Root.VIA_SHELL) RootShell.wrap(command) else command, timeoutMs)
    }

    /**
     * 1.0.33: the app's own su. Refused or absent su is not retried for 30 s (each try is one
     * process spawn, and some root managers log every refusal).
     */
    private fun tryRootDirect(): Boolean {
        if (!prefs.useRoot) return false
        val now = System.nanoTime()
        if (rootRefusedNs != 0L && now - rootRefusedNs < 30_000_000_000L) return false
        if (!RootShell.available()) { rootRefusedNs = now; return false }
        root = Root.DIRECT
        set(State.CONNECTED, root.vi)
        return true
    }

    fun disconnect() { conn?.close(); conn = null; root = Root.NONE; set(if (prefs.paired) State.DISCONNECTED else State.NOT_PAIRED) }

    fun forgetPairing() {
        disconnect(); prefs.paired = false; prefs.lastConnectPort = 0
        File(ctx.noBackupFilesDir, "adbkey.enc").delete()
        set(State.NOT_PAIRED, "Đã xóa khóa. Khởi động lại app trước khi ghép nối lại.")
    }
}
