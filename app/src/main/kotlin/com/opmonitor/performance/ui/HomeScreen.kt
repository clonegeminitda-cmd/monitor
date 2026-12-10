package com.opmonitor.performance.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.opmonitor.performance.adb.AdbManager
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.monitoring.LiveSnapshot

/** "Đo": connection state, the show/hide overlay button, and the live numbers of the app being measured. */
class HomeScreen(act: MainActivity) : Screen(act) {
    override val title = "Monitor"
    private lateinit var connDot: View
    private lateinit var connText: TextView
    private lateinit var connSub: TextView
    private lateinit var connBtn: TextView
    private lateinit var startBtn: TextView
    private lateinit var appIcon: ImageView
    private lateinit var appName: TextView
    private lateinit var status: TextView
    private lateinit var fpsBig: TextView
    private lateinit var ftText: TextView
    private lateinit var timer: TextView
    private val cells = HashMap<String, TextView>()
    private lateinit var spark: SparkView
    private var lastIconPkg: String? = null
    private val adbL: (AdbManager.Status) -> Unit = { renderConn(it) }
    private val liveL: (LiveSnapshot) -> Unit = { renderLive(it) }

    override fun build(): View = act.scroll(act.vbox(act.dp(16)) {
        val c = context
        // connection card
        addv(c.card {
            addv(c.hbox {
                connDot = c.dot(C.SUB); addv(connDot, c.dp(10), c.dp(10), end = c.dp(10))
                addv(c.vbox {
                    connText = c.text("", 15f, bold = true); addv(connText)
                    connSub = c.text("", 12.5f, C.SUB); addv(connSub, top = c.dp(2))
                }, 0, weight = 1f)
                connBtn = c.button("Kết nối", primary = false) { onConnClick() }.apply { textSize = 13f; setPadding(c.dp(12), c.dp(8), c.dp(12), c.dp(8)) }
                addv(connBtn, ViewGroup.LayoutParams.WRAP_CONTENT, start = c.dp(8))
            })
        })

        // live card
        addv(c.card {
            addv(c.hbox {
                appIcon = ImageView(c); addv(appIcon, c.dp(36), c.dp(36), end = c.dp(10))
                addv(c.vbox {
                    appName = c.text("Chưa đo", 16f, bold = true); addv(appName)
                    status = c.text("Bấm Hiện lớp phủ, mở game rồi chạm vào lớp phủ để đo. App tự nhận game đang mở.", 12.5f, C.SUB); addv(status, top = c.dp(2))
                }, 0, weight = 1f)
                timer = c.text("", 14f, C.SUB); addv(timer, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addv(c.hbox {
                gravity = Gravity.BOTTOM
                fpsBig = c.text(Fmt.NA, 56f, C.TEXT, bold = true); addv(fpsBig, ViewGroup.LayoutParams.WRAP_CONTENT)
                addv(c.vbox {
                    addv(c.text("FPS", 14f, C.SUB, bold = true))
                    ftText = c.text("", 13f, C.SUB); addv(ftText)
                }, ViewGroup.LayoutParams.WRAP_CONTENT, start = c.dp(10), bottom = c.dp(12))
            }, top = c.dp(8))
            spark = SparkView(c); addv(spark, h = c.dp(46), top = c.dp(4))
            fun cell(key: String, label: String): View = c.vbox {
                setPadding(0, c.dp(10), 0, c.dp(4))
                addv(c.text(label, 12f, C.SUB))
                val v = c.text(Fmt.NA, 17f, bold = true); cells[key] = v; addv(v, top = c.dp(2))
            }
            addv(c.grid(3, listOf(cell("cpu", "CPU tổng"), cell("prime", "Nhân Prime"), cell("perf", "Cụm Performance"),
                cell("gpu", "GPU Adreno"), cell("tb", "Nhiệt pin"), cell("tc", "Nhiệt CPU"),
                cell("pw", "Công suất pin"), cell("ram", "RAM dùng"), cell("bat", "Pin"))), top = c.dp(6))
        }, top = c.dp(12))

        startBtn = c.button("Hiện lớp phủ") { if (act.overlayShown) act.hideOverlay() else act.showOverlay(); it.postDelayed({ renderButton() }, 300) }
        addv(startBtn, top = c.dp(14))
        addv(c.text("Chạm lớp phủ để bắt đầu đo, chạm lần nữa để dừng và lưu. Kéo để đổi chỗ. Rời game quá 30 giây cũng tự dừng và lưu. Kiểu lớp phủ: ${listOf("Mini", "Chuẩn", "Pro")[app.prefs.overlayMode]} (đổi trong Cài đặt).", 12.5f, C.SUB, gravity = Gravity.CENTER), top = c.dp(10))
    })

    private fun onConnClick() {
        val st = app.adb.status.state
        if (st == AdbManager.State.NOT_PAIRED) act.showTab(2) else if (st != AdbManager.State.CONNECTED) app.adb.connectAsync() else act.showTab(2)
    }

    private fun renderConn(s: AdbManager.Status) {
        connText.text = s.state.vi
        connSub.text = when (s.state) {
            AdbManager.State.NOT_PAIRED -> "Cần ghép nối Gỡ lỗi không dây một lần để đo FPS, CPU, GPU."
            AdbManager.State.CONNECTED -> s.detail
            else -> s.detail.ifEmpty { "Bật Gỡ lỗi không dây (cần Wi-Fi) rồi bấm Kết nối." }
        }
        connDot.background = rounded(when (s.state) {
            AdbManager.State.CONNECTED -> C.GREEN; AdbManager.State.ERROR -> C.RED
            AdbManager.State.NOT_PAIRED, AdbManager.State.DISCONNECTED -> C.YELLOW; else -> C.ACCENT
        }, act.dp(5).toFloat())
        connBtn.text = when (s.state) { AdbManager.State.NOT_PAIRED -> "Ghép nối"; AdbManager.State.CONNECTED -> "Chi tiết"; else -> "Kết nối" }
    }

    private fun renderButton() {
        val shown = act.overlayShown
        startBtn.text = if (shown) "Ẩn lớp phủ" else "Hiện lớp phủ"
        startBtn.background = rounded(if (shown) C.CARD2 else C.ACCENT, act.dp(12).toFloat())
    }

    private fun renderLive(s: LiveSnapshot) {
        renderButton()
        val target = s.smoothTarget ?: com.opmonitor.performance.analysis.SmoothTarget.FALLBACK
        appName.text = s.label ?: if (s.running) "Đang chờ mở game…" else "Chưa đo"
        status.text = s.fpsStatus
        if (s.pkg != lastIconPkg) {
            lastIconPkg = s.pkg
            appIcon.setImageDrawable(s.pkg?.let { runCatching { act.packageManager.getApplicationIcon(it) }.getOrNull() })
        }
        timer.text = if (s.recording) Fmt.clock(s.sessionSeconds.toLong()) else ""
        fpsBig.text = Fmt.n(s.fps, 0)
        fpsBig.setTextColor(if (s.fps == null) C.SUB else fpsColor(s.fps, target))
        ftText.text = s.frameTimeMs?.let { "${Fmt.n(it, 1)} ms/khung" } ?: ""
        val m = s.sys
        cells["cpu"]?.text = if (m.cpuLoadPct != null) "${Fmt.pct(m.cpuLoadPct)} · bận ${Fmt.pct(m.cpuTotal)}" else Fmt.pct(m.cpuTotal)
        cells["prime"]?.text = m.cpuCores?.let { cores ->
            m.primeCores.takeIf { it.isNotEmpty() }?.joinToString(" · ") { c -> cores.getOrNull(c)?.takeIf { !it.isNaN() }?.let { Fmt.n(it, 0) + "%" } ?: Fmt.NA }
        } ?: Fmt.NA
        cells["perf"]?.text = Fmt.pct(m.cpuPerf)
        cells["gpu"]?.text = when {
            m.gpuLoadPct != null -> "${Fmt.pct(m.gpuLoadPct)} · bận ${Fmt.pct(m.gpu)}" + (m.gpuMhz?.let { " · ${Fmt.n(it, 0)} MHz" } ?: "")
            m.gpu != null -> "bận ${Fmt.pct(m.gpu)}"
            m.gpuNote?.startsWith("Đang khởi tạo") == true -> "…"
            m.gpuNote != null && s.adbConnected -> "Không đọc được"
            else -> Fmt.NA
        }
        cells["tb"]?.text = Fmt.temp(m.tempBattery)
        cells["tc"]?.text = Fmt.temp(m.tempCpu)
        cells["pw"]?.text = when { m.charging == true -> "Đang sạc"; else -> Fmt.watt(m.powerW) }
        cells["ram"]?.text = m.ramUsedMb?.let { Fmt.n(it / 1024, 1) + "/" + Fmt.n((m.ramTotalMb ?: 0.0) / 1024, 0) + " GB" } ?: Fmt.NA
        cells["bat"]?.text = Fmt.pct(m.batteryPct)
        spark.values = s.recentFps
        spark.target = target.toFloat()
        spark.invalidate()
    }

    override fun onShow() { app.adb.addListener(adbL); app.engine.addListener(liveL); renderButton() }
    override fun onHide() { app.adb.removeListener(adbL); app.engine.removeListener(liveL) }
}

/** Tiny FPS sparkline (last 90 s); gaps for missing seconds. */
class SparkView(ctx: android.content.Context) : View(ctx) {
    var values: List<Double?> = emptyList()
    var target = 45f
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.4f * d; color = C.FPS_LINE }
    private val t = Paint().apply { color = 0x5522C55E; strokeWidth = d }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        if (values.size < 2) return
        val mx = maxOf(60f, values.filterNotNull().maxOfOrNull { it.toFloat() } ?: 60f)
        val n = 90
        val step = width / (n - 1f)
        val off = n - values.size
        val ty = height * (1 - target / mx)
        c.drawLine(0f, ty, width.toFloat(), ty, t)
        path.reset(); var pen = false
        values.forEachIndexed { i, v ->
            if (v == null) { pen = false; return@forEachIndexed }
            val x = (off + i) * step; val y = height * (1 - v.toFloat() / mx) * 0.96f + height * 0.02f
            if (!pen) { path.moveTo(x, y); pen = true } else path.lineTo(x, y)
        }
        c.drawPath(path, p)
    }
}

fun LinearLayout.spacer(h: Int) = addv(View(context), h = h)
