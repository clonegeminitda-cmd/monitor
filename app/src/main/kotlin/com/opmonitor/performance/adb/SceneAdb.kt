package com.opmonitor.performance.adb

/**
 * Starts the ADB mode of Scene (com.omarea.vtools) through this app's own wireless-debugging
 * connection, so Scene needs neither a computer nor Shizuku.
 *
 * Scene 9.x activates ADB mode with one shell command, `sh <Scene data>/up.sh`, which it normally
 * asks the user to run from a PC. Scene writes that script itself (from its res/raw/up_adb_android12.sh);
 * the script copies Scene's `scene-daemon` and busybox to /data/local/tmp and starts the daemon as the
 * shell user. Scene then talks to the daemon over its own socket. This app only runs that script, the
 * same way a PC would; it does not change Scene. The daemon stops when the phone restarts.
 */
object SceneAdb {
    const val PKG = "com.omarea.vtools"
    const val DIR = "/storage/emulated/0/Android/data/$PKG"

    enum class Result(val vi: String) {
        OK("Đã bật ADB mode cho Scene. Mở Scene, nó tự nhận daemon."),
        ALREADY_RUNNING("Scene đã ở ADB mode (scene-daemon đang chạy)."),
        NOT_INSTALLED("Chưa cài Scene (com.omarea.vtools)."),
        NO_SCRIPT("Chưa có tệp kích hoạt. Mở Scene, chọn ADB mode một lần để Scene tạo tệp, rồi bấm lại."),
        FAILED("Đã chạy lệnh của Scene nhưng scene-daemon không chạy. Xem nhật ký."),
        UNKNOWN("Không đọc được kết quả. Xem nhật ký."),
    }

    /** One fixed command (pgrep/pkill match the process name, never -f: our own sh line contains the word). [restart] stops a running daemon first (like Scene's own "killall scene-daemon"). */
    fun command(restart: Boolean): String = buildString {
        append("S=$DIR; ")
        append("pm path $PKG >/dev/null 2>&1 || { echo @@NOAPP; exit 0; }; ")
        if (restart) append("pkill scene-daemon 2>/dev/null; sleep 1; ")
        else append("if pgrep scene-daemon >/dev/null 2>&1; then echo @@RUNNING; exit 0; fi; ")
        append("if [ ! -f \$S/up.sh ] || [ ! -f \$S/daemon ]; then echo @@NOFILES; exit 0; fi; ")
        append("echo @@LOG; sh \$S/up.sh 2>&1 | tail -n 15; sleep 1; ")
        append("if pgrep scene-daemon >/dev/null 2>&1; then echo @@OK; else echo @@FAIL; fi")
    }

    fun parse(out: String): Result = when {
        "@@NOAPP" in out -> Result.NOT_INSTALLED
        "@@RUNNING" in out -> Result.ALREADY_RUNNING
        "@@NOFILES" in out -> Result.NO_SCRIPT
        "@@OK" in out -> Result.OK
        "@@FAIL" in out -> Result.FAILED
        else -> Result.UNKNOWN
    }

    /** Runs the command over [adb]; logs Scene's own output. Throws if wireless debugging is not connected. */
    fun activate(adb: AdbManager, restart: Boolean = false): Result {
        val out = adb.exec(command(restart), timeoutMs = 40_000)
        val r = parse(out)
        com.opmonitor.performance.core.DiagLog.i("scene", "Kích hoạt Scene ADB: ${r.name}\n" + out.substringAfter("@@LOG", "").trim().take(1500))
        return r
    }
}
