package com.opmonitor.performance.adb

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * 1.0.33: root access on a rooted phone (KernelSU, Magisk, APatch), in two ways:
 *  - [run]: the app calls `su` itself (the root manager must allow "Monitor"); no wireless
 *    debugging needed at all;
 *  - [wrap]: over the wireless-debugging shell, the command is handed to `su` (the root manager
 *    must allow "Shell", which KernelSU does by default).
 * Either way the same fixed, read-only commands of [PrivilegedShell] run, only with root, so
 * SELinux no longer hides the GPU driver (kgsl), PSI or power-supply nodes.
 */
object RootShell {
    /** Runs [cmd] as root through the app's own `su`. Throws when su is missing, refused or too slow. */
    fun run(cmd: String, timeoutMs: Long = 8_000, maxBytes: Int = 4 * 1024 * 1024): String {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        runCatching { p.outputStream.close() }
        val buf = ByteArrayOutputStream()
        val reader = Thread({
            runCatching {
                val b = ByteArray(16 * 1024)
                val input = p.inputStream
                while (true) {
                    val n = input.read(b); if (n < 0) break
                    if (buf.size() + n > maxBytes) break
                    synchronized(buf) { buf.write(b, 0, n) }
                }
            }
        }, "opm-su").apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            throw AdbException("su không trả lời sau ${timeoutMs / 1000} giây")
        }
        reader.join(1_000)
        return synchronized(buf) { buf.toString(Charsets.UTF_8.name()) }
    }

    /** True when the app's own `su` gives uid 0 (fast: about 10 ms; false when su is absent or refused). */
    fun available(): Boolean = runCatching { isRoot(run("id", 4_000)) }.getOrDefault(false)

    fun isRoot(idOutput: String) = idOutput.contains("uid=0")

    /**
     * [cmd] for the wireless-debugging shell, run by `su`. The script travels base64-encoded so no
     * quoting of it can break: only [A-Za-z0-9+/=] appears inside the quotes.
     */
    fun wrap(cmd: String): String = "su -c \"\$(echo '" + b64(cmd.toByteArray()) + "' | base64 -d)\" 2>&1"

    /** Checks that `su` works from the wireless-debugging shell. */
    const val SHELL_PROBE = "su -c id 2>&1"

    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    /** Plain base64 (android.util.Base64 is a stub in unit tests). */
    internal fun b64(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xff
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else 0
            sb.append(ABC[b0 shr 2]).append(ABC[(b0 and 3 shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < data.size) ABC[(b1 and 15 shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < data.size) ABC[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }
}
