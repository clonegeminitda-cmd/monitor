package com.opmonitor.performance

import android.app.Application
import com.opmonitor.performance.adb.AdbManager
import com.opmonitor.performance.adb.SceneAdb
import com.opmonitor.performance.adb.SelfGrant
import com.opmonitor.performance.core.CrashLog
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Prefs
import com.opmonitor.performance.data.Exporter
import com.opmonitor.performance.data.SessionStore
import com.opmonitor.performance.monitoring.CapabilityScanner
import com.opmonitor.performance.monitoring.MonitorEngine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class OpmApp : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var adb: AdbManager; private set
    lateinit var caps: CapabilityScanner; private set
    lateinit var engine: MonitorEngine; private set
    lateinit var store: SessionStore; private set
    val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "opm-io").apply { isDaemon = true } }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Exporter.appVersion = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        prefs = Prefs(this)
        adb = AdbManager(this, prefs)
        caps = CapabilityScanner(this)
        engine = MonitorEngine(this)
        store = SessionStore(this)
        DiagLog.i("app", "Khởi động ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.DISPLAY}")
        io.execute { runCatching { store.upgradeHeadlines() }.onFailure { DiagLog.e("store", "Tính lại phiên cũ lỗi", it) } }
        if (prefs.paired || prefs.useRoot) adb.connectAsync()
        adb.addListener { st ->
            // First thing on every connect: grant usage access + overlay if either is missing, so the
            // first pairing ends with both granted (replaces the old "Cấp quyền qua ADB" button).
            if (st.state == AdbManager.State.CONNECTED) io.execute { autoGrant() }
            // 1.0.33: root opens other sources than the shell, so a change of access rescans
            if (st.state == AdbManager.State.CONNECTED && (caps.needsScan || caps.scannedRoot != adb.root.name)) io.execute { runCatching { caps.scan() } }
            if (st.state == AdbManager.State.CONNECTED && prefs.sceneAutoStart)
                io.execute { runCatching { SceneAdb.activate(adb) }.onFailure { DiagLog.e("scene", "Tự kích hoạt Scene lỗi", it) } }
        }
    }

    @Volatile private var lastGrantFailure: SelfGrant.Outcome.Failed? = null
    @Volatile private var lastGrantFailureMs = 0L

    /** Blocking (io thread). Shows a toast only when something was actually granted or still missing. */
    fun autoGrant(force: Boolean = false): SelfGrant.Outcome {
        // 1.0.19: a refused grant is not retried (and toasted) on every connection event
        val now = android.os.SystemClock.elapsedRealtime()
        lastGrantFailure?.let { if (!force && now - lastGrantFailureMs < 60_000 && !SelfGrant.check(this).complete) return it }
        val o = SelfGrant.ensure({ adb.exec(it) }, { SelfGrant.check(this) })
        if (o is SelfGrant.Outcome.Failed) { lastGrantFailure = o; lastGrantFailureMs = now } else lastGrantFailure = null
        val msg = when (o) {
            is SelfGrant.Outcome.Granted -> "Đã tự cấp quyền: " + o.names.joinToString(", ")
            // 1.0.33: usage access is optional while connected (the foreground app is read through the
            // shell instead), so a refusal of only that one is logged, not toasted on every connect.
            is SelfGrant.Outcome.Failed -> if (o.missing.all { it == SelfGrant.USAGE_NAME }) null
                else "Chưa cấp được: " + o.missing.joinToString(", ") + ". Hãy bật tay trong Cài đặt, hoặc bật \"Tắt giám sát quyền\" trong Tùy chọn nhà phát triển rồi kết nối lại."
            else -> null
        }
        if (msg != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
        }
        return o
    }
}
