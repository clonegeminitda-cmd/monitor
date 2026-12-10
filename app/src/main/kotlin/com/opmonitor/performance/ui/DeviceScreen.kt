package com.opmonitor.performance.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.opmonitor.performance.adb.AdbManager
import com.opmonitor.performance.adb.PairingNotifier
import com.opmonitor.performance.adb.SceneAdb
import com.opmonitor.performance.adb.SelfGrant
import com.opmonitor.performance.benchmark.BenchmarkRunner
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Fmt

/**
 * "Kết nối": wireless-debugging pairing guide, connection, Scene ADB, diagnostics. Usage access and
 * overlay are granted automatically on connect (OpmApp.autoGrant). The capability scan and dual-cell
 * calibration still run in the background; their results are only shown inside the diagnostic log.
 */
class DeviceScreen(act: MainActivity) : Screen(act) {
    override val title = "Kết nối"
    private lateinit var stateText: TextView
    private lateinit var stateSub: TextView
    private val adbL: (AdbManager.Status) -> Unit = { s ->
        stateText.text = s.state.vi
        stateText.setTextColor(if (s.state == AdbManager.State.CONNECTED) C.GREEN else if (s.state == AdbManager.State.ERROR) C.RED else C.TEXT)
        stateSub.text = s.detail
        if (s.state == AdbManager.State.CONNECTED) PairingNotifier.cancel(act)
    }

    override fun build(): View = act.scroll(act.vbox(act.dp(16)) {
        val c = act
        addv(c.card {
            stateText = c.text("", 17f, bold = true); addv(stateText)
            stateSub = c.text("", 13f, C.SUB); addv(stateSub, top = c.dp(2))
            addv(c.hbox {
                addv(c.button("Kết nối") {
                    // already connected: no new CONNECTED event, so re-check the two permissions here
                    if (app.adb.connected) app.io.execute { app.autoGrant(force = true) } else app.adb.connectAsync()
                }, 0, weight = 1f, end = c.dp(8))
                addv(c.button("Ngắt", false) { app.adb.disconnect() }, 0, weight = 1f)
            }, top = c.dp(12))
        })

        addv(c.sectionTitle("BENCHMARK HIỆU CHUẨN (1 PHÚT)"))
        addv(c.card {
            addv(c.text("Đo sức thật của CPU, GPU trong 1 phút để tính sức thực chính xác hơn. Chạy khi máy mát, không sạc.", 13f, C.SUB))
            val status = c.text("", 13f, C.YELLOW)
            val result = c.text(benchSummary(), 13f)
            var runner: BenchmarkRunner? = null
            lateinit var runBtn: TextView
            runBtn = c.button("Chạy benchmark") {
                val cur = runner
                if (cur != null) { cur.cancelled = true; status.text = "Đang hủy…"; return@button }
                if (!app.adb.connected) { act.toast("Chưa kết nối gỡ lỗi không dây"); return@button }
                if (app.engine.running) { act.toast("Hãy dừng phiên đo trước"); return@button }
                val r = BenchmarkRunner(app) { msg -> act.runOnUiThread { status.text = msg } }
                runner = r; runBtn.text = "Hủy"
                act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                Thread({
                    val res = r.runAndSave()
                    act.runOnUiThread {
                        runner = null; runBtn.text = "Chạy benchmark"
                        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        if (res != null) { status.text = "Xong. Kết quả đã lưu và dùng cho các phiên đo sau."; result.text = benchSummary() }
                    }
                }, "opm-bench-main").start()
            }
            addv(runBtn, top = c.dp(10))
            addv(status, top = c.dp(8))
            addv(result, top = c.dp(8))
            addv(c.button("Xóa hiệu chuẩn", false) {
                if (runner != null) return@button
                app.prefs.benchJson = ""; app.engine.reloadCalibration(); result.text = benchSummary(); status.text = ""
                act.toast("Đã xóa: sức thực quay về cách tính cũ")
            }, top = c.dp(8))
        })

        addv(c.sectionTitle("GHÉP NỐI LẦN ĐẦU (KHÔNG CẦN MÁY TÍNH)"))
        addv(c.card {
            val steps = listOf(
                "Bật Tùy chọn nhà phát triển: Cài đặt → Giới thiệu thiết bị → Phiên bản → chạm 7 lần vào \"Số hiệu bản dựng\".",
                "Bật Wi-Fi (không cần Internet).",
                "Bấm nút dưới → bật \"Gỡ lỗi không dây\" → chạm vào chữ đó → \"Ghép nối thiết bị bằng mã ghép nối\".",
                "Gõ mã 6 số vào ô nhập mã tự nảy lên.",
                "Báo thành công thì quay lại app. Lần sau chỉ cần bật Gỡ lỗi không dây.",
            )
            steps.forEachIndexed { i, s -> addv(c.text("${i + 1}. $s", 14f), top = if (i == 0) 0 else c.dp(8)) }
            addv(c.button("Mở Tùy chọn nhà phát triển") {
                // one button (1.0.23): start waiting for the pairing code, then open the settings page
                PairingNotifier.watchForCode(act) { ms -> app.adb.discoverPort("_adb-tls-pairing._tcp", ms) }
                act.openDeveloperOptions()
            }, top = c.dp(14))
            addv(c.text("Khởi động lại máy hoặc đổi Wi-Fi thì bật lại Gỡ lỗi không dây, không phải ghép nối lại.", 12f, C.SUB), top = c.dp(12))
        })

        addv(c.sectionTitle("SCENE ADB MODE"))
        addv(c.card {
            addv(c.text("Bật ADB mode cho Scene, không cần máy tính hay Shizuku.", 13f, C.SUB))
            val sceneState = c.text("", 13f)
            fun run(restart: Boolean) {
                sceneState.setTextColor(C.SUB); sceneState.text = "Đang kích hoạt…"
                app.io.execute {
                    val r = runCatching { SceneAdb.activate(app.adb, restart) }
                    act.runOnUiThread {
                        val ok = r.getOrNull() == SceneAdb.Result.OK || r.getOrNull() == SceneAdb.Result.ALREADY_RUNNING
                        sceneState.setTextColor(if (ok) C.GREEN else C.YELLOW)
                        sceneState.text = r.getOrNull()?.vi ?: (r.exceptionOrNull()?.message ?: "Lỗi")
                    }
                }
            }
            addv(c.hbox {
                addv(c.button("Kích hoạt Scene ADB") { run(false) }, 0, weight = 1f, end = c.dp(8))
                addv(c.button("Khởi động lại daemon", false) { run(true) }, 0, weight = 1f)
            }, top = c.dp(10))
            addv(sceneState, top = c.dp(8))
            addv(c.switchRow("Tự kích hoạt khi kết nối", "Mỗi lần kết nối, tự bật ADB mode cho Scene.", "Chỉ bật khi bạn bấm Kích hoạt.", app.prefs.sceneAutoStart) { app.prefs.sceneAutoStart = it }, top = c.dp(6))
        })

        addv(c.sectionTitle("THIẾT BỊ"))
        addv(c.card {
            val p = app.caps.deviceProps
            addv(c.kv("Model", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"))
            addv(c.kv("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"))
            addv(c.kv("SoC", p["ro.soc.model"] ?: com.opmonitor.performance.core.Compat.socModel()))
            addv(c.kv("Bản dựng", Build.DISPLAY))
            p["ro.build.version.oplusrom"]?.let { addv(c.kv("ColorOS/OxygenOS ROM", it)) }
            addv(c.text(Build.FINGERPRINT, 11.5f, C.SUB), top = c.dp(4))
            addv(c.button("Gửi báo cáo khả năng đo", false) {
                if (!app.adb.connected) { act.toast("Chưa kết nối gỡ lỗi không dây"); return@button }
                act.toast("Đang quét máy này…")
                app.io.execute {
                    runCatching { app.caps.scan() }
                    val report = capabilityReport()
                    act.runOnUiThread {
                        act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Monitor report", report))
                        runCatching {
                            act.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_SUBJECT, "Monitor: khả năng đo trên ${Build.MODEL}").putExtra(android.content.Intent.EXTRA_TEXT, report), "Gửi báo cáo"))
                        }.onFailure { act.toast("Đã sao chép báo cáo vào bộ nhớ tạm") }
                    }
                }
            }, top = c.dp(10))
            addv(c.text("Quét lại máy rồi chia sẻ danh sách mục đo được. Không có dữ liệu cá nhân.", 12f, C.SUB), top = c.dp(6))
        })

        addv(c.sectionTitle("NHẬT KÝ CHẨN ĐOÁN"))
        addv(c.card {
            addv(c.button("Xem / sao chép nhật ký", false) {
                val log = diagSummary() + "\n\n" + DiagLog.dump()
                AlertDialog.Builder(act).setTitle("Nhật ký").setMessage(log.take(2500) + if (log.length > 2500) "\n…\n" + log.takeLast(3500) else "")
                    .setPositiveButton("Sao chép") { _, _ ->
                        act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("OPM log", log)); act.toast("Đã sao chép")
                    }.setNeutralButton("Quét lại khả năng đo") { _, _ ->
                        // without shell the scan would save "needs connection" everywhere and stop auto-rescans
                        if (!app.adb.connected) { act.toast("Chưa kết nối gỡ lỗi không dây"); return@setNeutralButton }
                        act.toast("Đang quét lại khả năng đo…")
                        app.io.execute {
                            val r = runCatching { app.caps.scan() }
                            act.runOnUiThread { act.toast(if (r.isSuccess) "Đã quét lại khả năng đo" else "Quét lỗi: " + r.exceptionOrNull()?.message) }
                        }
                    }.setNegativeButton("Đóng", null).show()
            })
            addv(c.button("Xóa khóa ghép nối", false) {
                AlertDialog.Builder(act).setTitle("Xóa khóa ADB của app?").setMessage("Bạn sẽ phải ghép nối lại.")
                    .setPositiveButton("Xóa") { _, _ -> app.adb.forgetPairing() }.setNegativeButton("Hủy", null).show()
            }.apply { setTextColor(C.RED) }, top = c.dp(8))
        })
    })

    /** Short, shareable result of the capability scan (1.0.27): one line per item, plus the scan's own log lines. */
    private fun capabilityReport(): String {
        val p = app.caps.deviceProps
        val sb = StringBuilder()
        val ver = runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull() ?: "?"
        sb.append("MONITOR $ver · BÁO CÁO KHẢ NĂNG ĐO\n")
        sb.append("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        sb.append("SoC ${p["ro.soc.model"] ?: com.opmonitor.performance.core.Compat.socModel()} · nền ${p["ro.board.platform"] ?: "?"} · ${Build.DISPLAY}\n")
        val g = SelfGrant.check(act)
        sb.append("Quyền: dữ liệu sử dụng ${if (g.usage) "có" else "thiếu"} · lớp phủ ${if (g.overlay) "có" else "thiếu"}\n\n")
        for (cap in app.caps.results) {
            val mark = when (cap.status.name) { "DIRECT", "CALCULATED" -> "✓"; "ESTIMATED" -> "≈"; "TEMP_UNAVAILABLE" -> "?"; else -> "✗" }
            sb.append("$mark ${cap.label}: ${cap.source.take(70)}\n   ${cap.detail.take(220)}\n")
        }
        val lines = DiagLog.dump().lines().filter { l -> listOf("[caps]", "[mdns]", "[grant]", "[tls]", "[bench]").any { it in l } || "caps" in l.take(40) }.takeLast(25)
        if (lines.isNotEmpty()) sb.append("\nNhật ký quét:\n").append(lines.joinToString("\n") { it.take(300) })
        return sb.toString()
    }

    /** What the removed "Khả năng đo" and "Hiệu chuẩn pin kép" cards showed, as text at the top of the log. */
    private fun diagSummary(): String {
        val sb = StringBuilder()
        val g = SelfGrant.check(act)
        sb.append("QUYỀN: dữ liệu sử dụng ").append(if (g.usage) "có" else "THIẾU").append(" · lớp phủ ").append(if (g.overlay) "có" else "THIẾU")
        val caps = app.caps.results
        sb.append("\n\nKHẢ NĂNG ĐO")
        if (caps.isEmpty()) sb.append(": chưa quét (tự quét khi kết nối gỡ lỗi không dây)")
        else {
            sb.append(" (quét lúc ${Fmt.dateTime(app.caps.scannedAt)})")
            for (cap in caps) sb.append("\n• ${cap.label}: ${cap.status.vi} · ${cap.source} — ${cap.detail.take(160)}")
        }
        val cal = app.engine.batteryModel.calibration()
        sb.append("\n\nPIN KÉP: ${cal.domain.vi} · ×${Fmt.n(cal.factor, 0)} · tin cậy ${cal.confidence.vi} · áp ${cal.voltageLevel}")
        cal.impliedFullMah?.let { sb.append(" · đầy suy ra ${Fmt.n(it, 0)} mAh") }
        cal.notes.forEach { sb.append("\n• $it") }
        return sb.toString()
    }

    private fun benchSummary(): String = com.opmonitor.performance.benchmark.BenchResult.shortFromJson(app.prefs.benchJson)
        ?: "Chưa chạy lần nào."

    override fun onShow() { app.adb.addListener(adbL) }
    override fun onHide() { app.adb.removeListener(adbL) }
}
