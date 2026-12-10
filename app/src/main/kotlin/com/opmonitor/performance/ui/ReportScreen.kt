package com.opmonitor.performance.ui

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import com.opmonitor.performance.analysis.Culprit
import com.opmonitor.performance.analysis.CulpritAnalyzer
import com.opmonitor.performance.analysis.EnergyAnalyzer
import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.analysis.LockKind
import com.opmonitor.performance.analysis.Percentile
import com.opmonitor.performance.analysis.SmoothTarget
import com.opmonitor.performance.analysis.Stats
import com.opmonitor.performance.analysis.StutterAnalyzer
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.data.Exporter
import com.opmonitor.performance.data.SessionData
import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.Severity

/** Scene-style session report: headline grid, FPS/temperature chart, lag analysis, sources. */
class ReportScreen(act: MainActivity, private val sessionId: Long) : Screen(act) {
    private companion object { const val LOCK_SHADE = 0x26F59E0B; const val HEAT_SHADE = 0x2EEF4444 }
    override val title = "Báo cáo"
    private var data: SessionData? = null
    /** A target picked on the chip row; null = the session's own (1.0.28: from its first minute). */
    private var manual: Int? = null
    private var autoTarget = SmoothTarget.FALLBACK
    private val target get() = manual ?: autoTarget
    private lateinit var body: LinearLayout

    override fun build(): View {
        body = act.vbox(act.dp(16))
        body.addv(act.text("Đang tải…", 14f, C.SUB))
        if (data == null) app.io.execute {
            val d = app.store.load(sessionId)
            act.runOnUiThread { data = d; render() }
        } else render()
        return act.scroll(body)
    }

    private fun render() {
        body.removeAllViews()
        val d = data ?: run { body.addv(act.text("Không tìm thấy phiên này.", 14f, C.SUB)); return }
        val c = act
        val secs = d.seconds
        autoTarget = SmoothTarget.forSession(d.meta.extra, secs)
        // 1.0.30: the cells are the whole session; the yellow line on top gives AVG / 1% Low without
        // the game's own caps. Stutter events still leave those stretches out (the game chose them).
        val scope = d.scope
        val fps = FpsStatistics.summarize(d.frames, secs, target)
        val noCap = if (scope.excluded.isNotEmpty()) FpsStatistics.summarize(scope.frames, scope.seconds, target) else null
        val heatS = d.heatLockedSeconds
        val events = d.scopedEvents
        val clocks = d.meta.extra.optDouble("primeMaxMhz").takeIf { !it.isNaN() } to d.meta.extra.optDouble("perfMaxMhz").takeIf { !it.isNaN() }
        val culprits = events.associateWith { CulpritAnalyzer.classify(it, secs, clocks.first, clocks.second) }
        val en = EnergyAnalyzer.summarize(secs)
        val m = d.meta
        val estSecs = secs.count { it.fps != null && it.flags and com.opmonitor.performance.model.SecondSample.FLAG_FPS_ESTIMATED != 0 }
        // Without per-frame timestamps the frame-based smoothness is unavailable: show the Scene-like
        // "% of seconds at or above target" instead, and say so.
        val smoothVal = fps.smoothnessPct ?: fps.secondsAtOrAboveTargetPct

        // header
        body.addv(c.hbox {
            addv(ImageView(c).apply { setImageDrawable(runCatching { c.packageManager.getApplicationIcon(m.pkg) }.getOrNull()) }, c.dp(36), c.dp(36), end = c.dp(12))
            addv(c.vbox {
                addv(c.text(m.title ?: m.appLabel, 17f, bold = true))
                addv(c.text(Fmt.dateTime(m.startWall) + " · " + Fmt.duration(m.durationS.toLong()) +
                    (m.extra.optString("gameRes").takeIf { it.isNotEmpty() }?.let { r -> " · $r" + (Regex("(\\d+)\\D+(\\d+)").find(r)?.let { g -> com.opmonitor.performance.core.ResolutionName.short(g.groupValues[1].toInt(), g.groupValues[2].toInt()) }?.let { " $it" } ?: "") } ?: ""), 12.5f, C.SUB))
            }, 0, weight = 1f)
        })

        // headline: the numbers that matter, then a one-line verdict
        val tbStat = Stats.of(secs.map { it.tempBattery })
        val hard = events.filter { it.severity != Severity.LIGHT }
        val keyEvents = hard.ifEmpty { events }
        val suspects = keyEvents.mapNotNull { culprits[it] }.groupingBy { it.main }.eachCount().toList()
            .sortedWith(compareBy<Pair<Culprit, Int>> { it.first == Culprit.NO_DATA }.thenByDescending { it.second })
        body.addv(c.card {
            if (noCap != null) addv(c.text("Bỏ ${Fmt.duration(scope.excludedSeconds.toLong())} game tự khóa FPS: AVG ${Fmt.n(noCap.avgFps)} · 1% Low ${Fmt.n(noCap.low1)}", 12.5f, C.YELLOW, bold = true, gravity = Gravity.CENTER), bottom = c.dp(2))
            if (heatS > 0) addv(c.text("Máy khóa FPS vì nóng ${Fmt.duration(heatS.toLong())}, vẫn tính vào số dưới.", 12.5f, C.RED, bold = true, gravity = Gravity.CENTER), bottom = c.dp(2))
            addv(c.grid(4, listOf(
                c.statCell("AVG", Fmt.n(fps.avgFps), "FPS", hint = "Số khoảng khung hình × 1000 / tổng frame time"),
                c.statCell("1% Low", Fmt.n(fps.low1), "FPS", hint = "Trung bình FPS của 1 % số giây thấp nhất (ít nhất 1 giây), như Scene. Bản theo từng khung nằm trong Chi tiết"),
                c.statCell("MIN", Fmt.n(fps.minFps), "FPS", hint = "FPS thấp nhất trong các giây đã đo (giây mất dữ liệu không tính là 0)"),
                c.statCell("≥${target}FPS", Fmt.n(smoothVal) + if (smoothVal != null) "%" else "", "Mượt",
                    hint = if (fps.smoothnessPct != null) "Tỷ lệ khung hình có frame time ≤ 1000/$target ms (+0,5 ms dung sai vsync)"
                        else "Tỷ lệ số giây có FPS ≥ $target (phiên này không có frame time từng khung)"),
                c.statCell("KHỰNG", hard.size.toString(), "vừa + nặng", if (hard.any { it.severity == Severity.SEVERE }) C.RED else C.ACCENT,
                    hint = "Khung dài ≥3 lần nhịp xung quanh hoặc ≥50 ms. Nhẹ: ${events.size - hard.size} lần"),
                c.statCell("MAX", Fmt.n(tbStat.max), "Nhiệt pin °C", C.TEMP),
                c.statCell("AVG", Fmt.n(en.avgPowerW, 2), "Công suất W", C.POWER, hint = "Công suất xả pin (không phải công suất CPU/GPU), trung bình theo thời gian"),
                c.statCell("PIN TỤT", com.opmonitor.performance.analysis.batteryDropText(en.batteryDropPct),
                    if (en.chargingSeconds > 0) "có sạc" else en.energyWh?.let { Fmt.n(it * 1000, 0) + " mWh" } ?: "Pin",
                    if ((en.batteryDropPct ?: 0.0) < 0) C.GREEN else C.POWER,
                    hint = "Mức pin lúc bắt đầu trừ lúc kết thúc phiên; Android báo theo từng 1 %."),
            )))
            // "% sức thực" (1.0.15): busy × clock / max clock, numbers and a compact chart in the summary
            val cpuL = Stats.of(secs.map { it.cpuLoadPct }); val gpuL = Stats.of(secs.map { it.gpuLoadPct })
            if (cpuL.avg != null || gpuL.avg != null) {
                val loadHint = "Sức thực = % bận × xung / xung tối đa (ước lượng): phần sức chip thực sự dùng, không phải thời gian bận"
                addv(c.grid(4, listOf(
                    c.statCell("AVG", Fmt.n(cpuL.avg, 0) + if (cpuL.avg != null) "%" else "", "CPU sức thực", C.CPU, hint = loadHint),
                    c.statCell("MAX", Fmt.n(cpuL.max, 0) + if (cpuL.max != null) "%" else "", "CPU sức thực", C.CPU, hint = loadHint),
                    c.statCell("AVG", Fmt.n(gpuL.avg, 0) + if (gpuL.avg != null) "%" else "", "GPU sức thực", C.GPU, hint = loadHint),
                    c.statCell("MAX", Fmt.n(gpuL.max, 0) + if (gpuL.max != null) "%" else "", "GPU sức thực", C.GPU, hint = loadHint),
                )), top = c.dp(4))
                fun la(f: (SecondSample) -> Double?) = FloatArray(secs.size) { i -> f(secs[i])?.toFloat() ?: Float.NaN }
                val loadChart = ChartView(c).apply {
                    leftUnit = "%"; leftMinRange = 100f; leftStep = 25f
                    series = listOfNotNull(
                        if (cpuL.avg != null) ChartView.Series("CPU sức thực", C.CPU, la { it.cpuLoadPct }, ChartView.Axis.PERCENT, "%") else null,
                        if (gpuL.avg != null) ChartView.Series("GPU sức thực", C.GPU, la { it.gpuLoadPct }, ChartView.Axis.PERCENT, "%") else null,
                    )
                    bands = lockBands(d)
                    markers = hard.map { ChartView.Marker(it.tMs / 1000f, if (it.severity == Severity.SEVERE) C.RED else C.YELLOW) }
                }
                addv(loadChart, h = c.dp(120), top = c.dp(6))
                addv(legend(loadChart), top = c.dp(2))
            }
            val verdict = when {
                events.isEmpty() -> "Không phát hiện khựng."
                suspects.isEmpty() -> "${events.size} lần khựng nhẹ."
                else -> "Nghi phạm chính: ${suspects[0].first.vi} (${suspects[0].second}/${keyEvents.size} lần)" +
                    (suspects.getOrNull(1)?.let { " · ${it.first.vi} ${it.second}" } ?: "") + "."
            }
            addv(c.text(verdict, 13.5f, bold = true, gravity = Gravity.CENTER), top = c.dp(6))
            // Why 1% Low sits far below an even-looking chart: frames shown twice (one repeated image each)
            val slow = FpsStatistics.slowFrames(d.frames.frameTimeMs)
            val lowF = fps.low1Frame; val avgF = fps.avgFps
            if (slow != null && lowF != null && avgF != null && lowF < 0.8 * avgF && slow.sharePct >= 1.0) {
                addv(c.text("Theo từng khung, 1% Low là ${Fmt.n(lowF)}: ${Fmt.n(slow.sharePct, 1)} % khung hiện lâu gấp ~${Fmt.n(slow.meanMs / slow.medianMs, 0)} lần nhịp thường " +
                    "(TB ${Fmt.n(slow.meanMs, 0)} ms so với ${Fmt.n(slow.medianMs, 1)} ms), mỗi khung như vậy là một nhịp hình bị lặp. FPS từng giây không thấy vì mỗi giây chỉ mất 1–2 khung.",
                    12f, C.SUB, gravity = Gravity.CENTER), top = c.dp(4))
            }
        }, top = c.dp(12))
        val presets = listOf(30, 45, 60, 90, 120)
        body.addv(c.chipRow(listOf("Tự động $autoTarget") + presets.map { "Mục tiêu $it" }, manual?.let { presets.indexOf(it) + 1 } ?: 0) { i ->
            manual = if (i == 0) null else presets[i - 1]; render()
        }, top = c.dp(8))
        body.addv(c.text("Mốc mượt tự động = mốc FPS phổ biến gần nhất với trung bình nửa số giây nhanh nhất phút đầu.", 11.5f, C.SUB, gravity = Gravity.CENTER), top = c.dp(4))

        // main chart
        val tempSrc = 0 // 1.0.28: the temperature line is always the battery (the setting was removed)
        val tempName = listOf("Nhiệt pin", "Nhiệt CPU", "Nhiệt vỏ")[tempSrc]
        fun arr(f: (SecondSample) -> Double?) = FloatArray(secs.size) { i -> f(secs[i])?.toFloat() ?: Float.NaN }
        val strong = events.filter { it.severity != Severity.LIGHT }.map { ChartView.Marker(it.tMs / 1000f, if (it.severity == Severity.SEVERE) C.RED else C.YELLOW) }
        val chart = ChartView(c).apply {
            series = listOf(
                ChartView.Series("FPS", C.FPS_LINE, arr { it.fps }, ChartView.Axis.LEFT, "", decimals = 0),
                ChartView.Series(tempName, C.TEMP, arr { when (tempSrc) { 1 -> it.tempCpu; 2 -> it.tempSkin; else -> it.tempBattery } }, ChartView.Axis.RIGHT, "°C", decimals = 1),
                ChartView.Series("Công suất", C.POWER, arr { it.powerW?.let { w -> w * 10 } }, ChartView.Axis.PERCENT, " W", visible = false, decimals = 2, tipScale = 10f),
            )
            bands = lockBands(d)
            markers = strong
        }
        fun chartCard(title: String?, ch: ChartView, h: Int, note: String) = body.addv(c.card {
            setPadding(c.dp(6), c.dp(10), c.dp(6), c.dp(8))
            if (title != null) addv(c.text(title, 13f, C.SUB, bold = true), top = 0, bottom = c.dp(4))
            addv(ch, h = c.dp(h))
            addv(legend(ch), top = c.dp(4))
            addv(c.text(note, 11f, C.SUB, gravity = Gravity.CENTER), top = c.dp(2))
        }, top = c.dp(10))
        chartCard(null, chart, 220, "Chụm để phóng to · chạm để xem số · vạch đỏ/vàng: khựng" + (if (d.scope.excluded.isNotEmpty()) " · vàng nhạt: game tự khóa" else "") + (if (heatS > 0) " · đỏ nhạt: máy khóa vì nóng" else ""))

        // CPU % and GPU %
        val hasLoad = secs.any { it.gpuLoadPct != null }
        val hasCpuLoad = secs.any { it.cpuLoadPct != null }
        val usage = ChartView(c).apply {
            leftUnit = "%"; leftMinRange = 100f; leftStep = 20f
            series = (if (hasCpuLoad) listOf(
                ChartView.Series("CPU", C.CPU, arr { it.cpuLoadPct }, ChartView.Axis.PERCENT, "%"),
                ChartView.Series("CPU bận", C.CPU_CORE, arr { it.cpuTotal }, ChartView.Axis.PERCENT, "%", visible = false),
            ) else listOf(
                ChartView.Series("CPU bận", C.CPU, arr { it.cpuTotal }, ChartView.Axis.PERCENT, "%"),
            )) + (if (hasLoad) listOf(
                ChartView.Series("GPU", C.GPU, arr { it.gpuLoadPct }, ChartView.Axis.PERCENT, "%"),
                ChartView.Series("GPU bận", C.ORANGE_SOFT, arr { it.gpu }, ChartView.Axis.PERCENT, "%", visible = false),
            ) else listOf(
                ChartView.Series("GPU bận", C.GPU, arr { it.gpu }, ChartView.Axis.PERCENT, "%"),
            )) + listOfNotNull(
                ChartView.Series("Nhân max", C.CPU_CORE, arr { it.cpuMaxCore }, ChartView.Axis.PERCENT, "%", visible = false),
                ChartView.Series("Luồng max", C.THREAD, arr { it.threadPct }, ChartView.Axis.PERCENT, "%", visible = false),
                if (secs.any { it.gpuGamePct != null }) ChartView.Series("GPU game", C.ACCENT, arr { it.gpuGamePct }, ChartView.Axis.PERCENT, "%", visible = false) else null,
            )
            bands = lockBands(d)
            markers = strong
        }
        if (secs.any { it.cpuTotal != null || it.gpu != null })
            chartCard("CPU % · GPU %", usage, 170,
                (if (hasCpuLoad) "CPU, GPU: sức thực (bận × xung / xung tối đa, ước lượng). " else if (hasLoad) "GPU: sức thực (bận × xung / xung tối đa, ước lượng). " else "") +
                "\"bận\": thời gian có việc, không xét xung.")

        // CPU and GPU clocks (MHz): CPU on the left axis, GPU on the right (different ranges)
        val hasCpuClk = secs.any { it.freqPrimeMhz != null || it.freqPerfMhz != null }
        val hasGpuClk = secs.any { it.gpuMhz != null }
        if (hasCpuClk || hasGpuClk) {
            val clocksChart = ChartView(c).apply {
                leftUnit = "MHz"; rightUnit = "MHz"; leftMinRange = 1000f; leftStep = 1000f
                series = listOfNotNull(
                    if (hasCpuClk) ChartView.Series("Xung Prime", C.CPU, arr { it.freqPrimeMhz }, ChartView.Axis.LEFT, " MHz") else null,
                    if (hasCpuClk) ChartView.Series("Xung Perf", C.CPU_CORE, arr { it.freqPerfMhz }, ChartView.Axis.LEFT, " MHz") else null,
                    if (secs.any { it.capPrimeMhz != null }) ChartView.Series("Trần Prime", C.ORANGE_SOFT, arr { it.capPrimeMhz }, ChartView.Axis.LEFT, " MHz", visible = false) else null,
                    if (hasGpuClk) ChartView.Series("Xung GPU", C.GPU, arr { it.gpuMhz }, ChartView.Axis.RIGHT, " MHz") else null,
                )
                bands = lockBands(d)
                markers = strong
            }
            chartCard("XUNG CPU · GPU", clocksChart, 170,
                (if (hasCpuClk) "Trục trái: xung CPU trung bình mỗi lần đọc. " else "Máy không cho đọc xung CPU. ") +
                    (if (hasGpuClk) "Trục phải: xung GPU." else "Không có xung GPU trong phiên này."))
        }

        if (d.locks.isNotEmpty()) locks(d)

        // worst stutters, one line each with their suspect
        if (events.isNotEmpty()) {
            body.addv(c.sectionTitle("KHỰNG NẶNG NHẤT"))
            body.addv(c.card {
                val worst = keyEvents.sortedByDescending { it.severity.ordinal * 1_000_000 + (it.frameTimeMs ?: 0.0).toInt() }.take(5).sortedBy { it.tMs }
                worst.forEachIndexed { i, e ->
                    if (i > 0) addv(c.divider(), h = 1, top = c.dp(6))
                    val r = culprits[e]
                    val col = if (e.severity == Severity.SEVERE) C.RED else if (e.severity == Severity.MEDIUM) C.YELLOW else C.TEXT
                    addv(c.text("${Fmt.clock(e.tMs / 1000)} · ${e.frameTimeMs?.let { "${Fmt.n(it, 0)} ms" } ?: "${e.durationMs / 1000} s FPS thấp"} · ${r?.main?.vi ?: "?"}", 13.5f, col, bold = true), top = c.dp(if (i > 0) 6 else 0))
                    r?.let { addv(c.text(it.text, 12f, C.SUB), top = c.dp(1)) }
                }
            })
        }

        // everything else: folded, one tap away
        body.addv(c.sectionTitle("CHI TIẾT"))
        fold("FPS & frame time") {
            secs.mapNotNull { it.fps }.takeIf { it.isNotEmpty() }?.let { ps ->
                addv(c.kv("AVG theo giây (trung bình FPS từng giây)", Fmt.n(ps.average()) + " FPS"))
            }
            addv(c.kv("MAX FPS / phương sai (VARIANCE)", "${Fmt.n(fps.maxFps)} / ${Fmt.n(fps.varianceFps2)} FPS²"))
            addv(c.kv("1% Low theo khung (1000 / P99)", "${Fmt.n(fps.low1Frame)} FPS"))
            addv(c.kv("5% Low / 0,1% Low theo khung", "${Fmt.n(fps.low5)} / ${Fmt.n(fps.low01)} FPS"))
            FpsStatistics.slowFrames(d.frames.frameTimeMs)?.let { addv(c.kv("Khung hiện lâu ≥1,5× nhịp thường", "${Fmt.n(it.sharePct, 1)} % · TB ${Fmt.n(it.meanMs, 1)} ms")) }
            if (d.frames.size >= 100) {
                val worst = Percentile.slowestMean(d.frames.frameTimeMs.copyOf().also { it.sort() }, 1.0)
                addv(c.kv("TB 1% khung chậm nhất", worst?.let { "${Fmt.n(1000.0 / it)} FPS (${Fmt.n(it, 1)} ms)" } ?: Fmt.NA))
                addv(c.text("Số này nhạy với vài khung rất dài (chuyển cảnh, tải dữ liệu), nên thấp hơn nhiều so với 1% Low khi phiên có vài lần khựng.", 11.5f, C.SUB), top = c.dp(2))
            }
            addv(c.kv("Frame time P50 / P95", "${Fmt.n(fps.ftP50)} / ${Fmt.n(fps.ftP95)} ms"))
            addv(c.kv("Frame time P99 / P99,9", "${Fmt.n(fps.ftP99)} / ${Fmt.n(fps.ftP999)} ms"))
            addv(c.kv("Độ lệch chuẩn FPS", Fmt.n(fps.stdDevFps) + " FPS"))
            addv(c.kv("Ổn định nhịp khung hình", Fmt.pct(fps.pacingStabilityPct, 1)))
            addv(c.kv("Giây đạt ≥$target FPS", Fmt.pct(fps.secondsAtOrAboveTargetPct, 1)))
            addv(c.kv("Số khung hình đo được", Fmt.n(fps.frames.toDouble(), 0)))
            val perSecMax = FloatArray(secs.size) { Float.NaN }
            for (i in 0 until d.frames.size) {
                val s = d.frames.endMs[i] / 1000
                if (s in perSecMax.indices) perSecMax[s] = if (perSecMax[s].isNaN()) d.frames.frameTimeMs[i] else maxOf(perSecMax[s], d.frames.frameTimeMs[i])
            }
            addv(c.text("Khung chậm nhất mỗi giây", 12.5f, C.SUB), top = c.dp(8))
            addv(ChartView(c).apply { leftUnit = "ms"; leftMinRange = 40f; bands = lockBands(d); series = listOf(ChartView.Series("Frame time", C.ACCENT, perSecMax, ChartView.Axis.LEFT, " ms", decimals = 1)) }, h = c.dp(140))
            addv(c.text("FPS Low = 1000 / phân vị frame time. Không khẳng định giống thuật toán của Scene.", 11.5f, C.SUB), top = c.dp(4))
        }

        val cpuS = Stats.of(secs.map { it.cpuTotal }); val gpuS = Stats.of(secs.map { it.gpu })
        fold("CPU, GPU & nhiệt") {
            val cpuLoadS = Stats.of(secs.map { it.cpuLoadPct })
            if (cpuLoadS.avg != null) {
                addv(c.kv("CPU sức thực (TB / cao nhất)", "${Fmt.pct(cpuLoadS.avg)} / ${Fmt.pct(cpuLoadS.max)}"))
                addv(c.kv("Sức thực Prime / Performance (TB)", "${Fmt.pct(Stats.of(secs.map { it.cpuLoadPrime }).avg)} / ${Fmt.pct(Stats.of(secs.map { it.cpuLoadPerf }).avg)}"))
            }
            addv(c.kv("CPU bận, tổng (TB / cao nhất)", "${Fmt.pct(cpuS.avg)} / ${Fmt.pct(cpuS.max)}"))
            val core = Stats.of(secs.map { it.cpuMaxCore })
            addv(c.kv("Nhân bận nhất (TB / cao nhất)", "${Fmt.pct(core.avg)} / ${Fmt.pct(core.max)}"))
            addv(c.kv("Cụm Prime / Performance bận (TB)", "${Fmt.pct(Stats.of(secs.map { it.cpuPrime }).avg)} / ${Fmt.pct(Stats.of(secs.map { it.cpuPerf }).avg)}"))
            val fp = Stats.of(secs.map { it.freqPrimeMhz }); val ff = Stats.of(secs.map { it.freqPerfMhz })
            addv(c.kv("Xung TB Prime / Performance", "${ghz(fp.avg)} / ${ghz(ff.avg)}"))
            val cap = Stats.of(secs.map { it.capPrimeMhz }).min
            addv(c.kv("Trần xung Prime thấp nhất", ghz(cap) + (clocks.first?.let { " / ${ghz(it)}" } ?: "")))
            val thr = secs.filter { it.threadPct != null }
            val topName = thr.mapNotNull { it.threadName }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            addv(c.kv("Luồng nặng nhất", if (thr.isEmpty()) Fmt.NA else "${topName ?: "?"} · TB ${Fmt.pct(thr.mapNotNull { it.threadPct }.average())} / ${Fmt.pct(thr.maxOf { it.threadPct!! })}"))
            addv(c.kv("Game dùng CPU (TB, % mọi nhân)", Fmt.pct(Stats.of(secs.map { it.gameCpuPct }).avg)))
            fun stall(f: (SecondSample) -> Double?) = secs.mapNotNull(f).takeIf { it.isNotEmpty() }?.let { Fmt.n(it.sum(), 0) + " ms" } ?: Fmt.NA
            addv(c.kv("Chờ RAM / chờ đọc bộ nhớ (tổng)", "${stall { it.psiMemMs }} / ${stall { it.psiIoMs }}"))
            val loadS = Stats.of(secs.map { it.gpuLoadPct })
            if (loadS.avg != null) addv(c.kv("GPU sức thực (TB / cao nhất)", "${Fmt.pct(loadS.avg)} / ${Fmt.pct(loadS.max)}"))
            addv(c.kv("GPU bận (TB / cao nhất)", if (gpuS.avg == null) "Không đọc được" else "${Fmt.pct(gpuS.avg)} / ${Fmt.pct(gpuS.max)}"))
            Stats.of(secs.map { it.gpuGamePct }).avg?.let { addv(c.kv("GPU của riêng game (TB)", Fmt.pct(it))) }
            val mhzS = Stats.of(secs.map { it.gpuMhz })
            if (mhzS.avg != null) {
                val max = m.extra.optDouble("gpuMaxMhz").takeIf { !it.isNaN() }
                addv(c.kv("Xung GPU TB / cao nhất", "${Fmt.n(mhzS.avg, 0)} / ${Fmt.n(mhzS.max, 0)} MHz" +
                    (max?.let { " · tối đa ${Fmt.n(it, 0)} MHz (${m.extra.optString("gpuMaxSource").ifEmpty { "?" }})" } ?: "")))
            }
            addv(c.kv("Nhiệt pin TB / CPU / GPU / vỏ (cao)", "${Fmt.temp(tbStat.avg)} / ${Fmt.temp(Stats.of(secs.map { it.tempCpu }).max)} / ${Fmt.temp(Stats.of(secs.map { it.tempGpu }).max)} / ${Fmt.temp(Stats.of(secs.map { it.tempSkin }).max)}"))
            val nCores = secs.maxOfOrNull { it.cpuCores?.size ?: 0 } ?: 0
            if (nCores > 0) {
                val avgs = (0 until nCores).map { k -> secs.mapNotNull { it.cpuCores?.getOrNull(k)?.takeIf { v -> !v.isNaN() } }.takeIf { it.isNotEmpty() }?.average() }
                addv(c.text("Từng nhân (TB): " + avgs.mapIndexed { k, v -> "C$k ${Fmt.pct(v)}" }.joinToString("  "), 12f, C.SUB), top = c.dp(4))
            }
            addv(c.text("Luồng 100 % = một nhân chạy kín: CPU tổng thấp vẫn khựng được. " +
                (if (cpuLoadS.avg != null) "CPU sức thực = bận × xung / xung tối đa phần cứng (cpuinfo_max_freq) từng cụm, ước lượng: chế độ game hạ trần xung thì sức thực không lên được 100 %. " +
                    cpuMethodText(m.extra.optString("cpuLoadMethod")) + calibText(m.extra.optString("calib")) else "") + when (m.extra.optString("gpuSource")) {
                "gpuwork" -> "GPU bận: thời gian GPU có việc (gpuwork), trung bình ~3 s, không xét xung." +
                    (if (loadS.avg != null) " GPU sức thực = bận × xung / xung tối đa, cách trợ lý trò chơi tính. GPU bận cao ở xung thấp mà không khựng thì chưa phải nghẽn. " +
                        gpuMethodText(m.extra.optString("gpuLoadMethod")) else "")
                "" -> "Máy chặn mọi nguồn GPU."
                else -> "GPU %: bộ đếm busy kgsl."
            }, 11.5f, C.SUB), top = c.dp(4))
        }

        if (events.isNotEmpty()) fold("Tất cả lần khựng (${events.size})") {
            val bySev = events.groupBy { it.severity }
            addv(c.text(listOf(Severity.SEVERE, Severity.MEDIUM, Severity.LIGHT).joinToString(" · ") { "${it.vi} ${bySev[it]?.size ?: 0}" }, 13f, bold = true))
            addv(c.text("Nghi phạm là thứ đang kín tải lúc khựng (mẫu ~1 lần/giây), không phải kết luận chắc chắn. \"Không thấy nghẽn phần cứng\" thường do chính game (nạp shader, dữ liệu). Thấy khựng mà không có ở đây: thường do mạng.", 11.5f, C.SUB), top = c.dp(2))
            for (e in events.take(40)) {
                addv(c.divider(), h = 1, top = c.dp(6))
                addv(c.text("${Fmt.clock(e.tMs / 1000)} · ${e.kind.vi} · ${e.severity.vi}" + (e.frameTimeMs?.let { " · ${Fmt.n(it, 0)} ms" } ?: ""), 13f,
                    if (e.severity == Severity.SEVERE) C.RED else if (e.severity == Severity.MEDIUM) C.YELLOW else C.TEXT, bold = true), top = c.dp(6))
                culprits[e]?.let { r -> addv(c.text("${r.main.vi}: ${r.text}", 12f, C.ORANGE_SOFT), top = c.dp(1)) }
                addv(c.text(StutterAnalyzer.correlate(e, secs), 12f, C.SUB), top = c.dp(1))
            }
            if (events.size > 40) addv(c.text("… và ${events.size - 40} lần nữa (xem tệp JSON).", 12f, C.SUB), top = c.dp(6))
        }

        fold("Năng lượng & pin") {
            addv(c.kv("Công suất xả pin TB / cao / thấp", "${Fmt.watt(en.avgPowerW)} / ${Fmt.watt(en.maxPowerW)} / ${Fmt.watt(en.minPowerW)}"))
            addv(c.kv("Năng lượng / mỗi giờ chơi", "${en.energyWh?.let { Fmt.n(it * 1000, 0) + " mWh" } ?: Fmt.NA} / ${en.whPerHour?.let { Fmt.n(it, 2) + " Wh/h" } ?: Fmt.NA}"))
            addv(c.kv("Pin tụt / mỗi giờ", com.opmonitor.performance.analysis.batteryDropText(en.batteryDropPct) +
                (en.batteryDropPct?.takeIf { it > 0 && m.durationS >= 60 }?.let { " · " + Fmt.n(it * 3600 / m.durationS, 1) + "%/giờ" } ?: "")))
            addv(c.kv("Có số đo / khoảng trống / sạc", "${Fmt.duration(en.coveredSeconds.toLong())} / ${Fmt.duration(en.gapSeconds.toLong())} / ${Fmt.duration(en.chargingSeconds.toLong())}"))
            addv(c.kv("Pin kép · độ tin cậy", m.extra.optString("powerDomain") + " ×" + m.extra.optString("powerFactor") + " · " +
                when (m.extra.optString("powerConfidence")) { "VERIFIED" -> "đã đối chiếu"; "LIKELY" -> "khả năng cao"; else -> "chưa xác minh" }))
            addv(c.text("Công suất xả pin ước tính, không phải công suất CPU/GPU/SoC. " + m.extra.optString("powerNotes"), 11.5f, C.SUB), top = c.dp(4))
        }

        fold("Nguồn đo & chất lượng") {
            addv(c.kv("Nguồn FPS", when {
                estSecs == 0 -> "SurfaceFlinger present timestamp"
                estSecs == fps.measuredSeconds -> "Bộ đếm khung hợp thành (ước tính)"
                else -> "Timestamp + bộ đếm khung ($estSecs giây ước tính)"
            }))
            if (estSecs > 0) addv(c.text("Giây ước tính không có frame time từng khung, nên Low và độ mượt theo khung có thể trống.", 12f, C.YELLOW), top = c.dp(2))
            addv(c.kv("Loại FPS", "FPS hiển thị, chưa xác minh FPS render gốc"))
            addv(c.kv("Giây có FPS / thiếu dữ liệu", "${fps.measuredSeconds} / ${fps.missingSeconds}"))
            if (scope.excludedSeconds > 0) addv(c.kv("Giây game tự khóa FPS (bỏ ở dòng vàng)", scope.excludedSeconds.toString()))
            if (heatS > 0) addv(c.kv("Giây máy khóa FPS vì nóng", heatS.toString()))
            val head = m.extra.optInt("trimStartS", 0); val tail = m.extra.optInt("trimEndS", 0)
            if (head > 0 || tail > 0) addv(c.kv("Đã bỏ đầu / cuối phiên", "$head / $tail giây"))
            addv(c.kv("Lần đọc OK / lỗi / tràn", "${m.extra.optInt("pollOk")} / ${m.extra.optInt("pollFail")} / ${m.extra.optInt("overflows")}"))
            addv(c.kv("Chế độ lấy mẫu", listOf("Tiết kiệm", "Cân bằng", "Chuyên sâu").getOrElse(m.extra.optInt("samplingMode", 1)) { "?" }))
            addv(c.kv("Pin / nhiệt lúc bắt đầu · sạc", "${Fmt.pct(m.extra.optDouble("startBattery").takeIf { !it.isNaN() })} / ${Fmt.temp(m.extra.optDouble("startTemp").takeIf { !it.isNaN() })} · ${if (m.extra.optBoolean("charging")) "có" else "không"}"))
            val res = m.extra.optString("gameRes")
            addv(c.kv("Độ phân giải game", if (res.isEmpty()) "Không đọc được" else com.opmonitor.performance.core.ResolutionName.label(res) +
                (m.extra.optString("gameResShown").takeIf { it.isNotEmpty() && it != res }?.let { " (hiển thị trên ${com.opmonitor.performance.core.ResolutionName.label(it)})" } ?: "") +
                (m.extra.optString("gameResAll").takeIf { it.contains(",") }?.let { " · đổi trong phiên: $it" } ?: "")))
            addv(c.kv("Thiết bị", m.device.optString("model") + " · Android " + m.device.optString("android") + " · màn " + com.opmonitor.performance.core.ResolutionName.label(m.extra.optString("resolution", "?"))))
            addv(c.text("Layer: " + m.extra.optString("layers").ifEmpty { "?" } + (m.extra.optString("frameWindow").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""), 11.5f, C.SUB), top = c.dp(2))
            addv(c.text("Bản dựng: " + m.device.optString("build") + (m.device.optString("oplusrom").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""), 11.5f, C.SUB))
        }

        // actions
        body.addv(c.hbox {
            addv(c.button("Xuất CSV", false) { act.exportFile("OPM_${m.pkg}_${Fmt.fileStamp(m.startWall)}.csv", "text/csv", Exporter.csv(d)) }, 0, weight = 1f, end = c.dp(8))
            addv(c.button("Xuất JSON", false) { act.exportFile("OPM_${m.pkg}_${Fmt.fileStamp(m.startWall)}.json", "application/json", Exporter.json(d, target)) }, 0, weight = 1f)
        }, top = c.dp(16))
        body.addv(c.hbox {
            addv(c.button("Đổi tên", false) { rename() }, 0, weight = 1f, end = c.dp(8))
            addv(c.button("Xóa phiên", false) { confirmDelete() }.apply { setTextColor(C.RED) }, 0, weight = 1f)
        }, top = c.dp(8))
    }

    /** Folded detail section; stays open across re-renders (target change, lock toggle). */
    private val openFolds = HashSet<String>()

    private fun fold(title: String, build: LinearLayout.() -> Unit) {
        val c = act
        val key = title.substringBefore(" (")
        val box = c.card(build).apply { visibility = if (key in openFolds) View.VISIBLE else View.GONE }
        val head = c.text("", 14.5f, bold = true).apply { setPadding(c.dp(4), c.dp(10), 0, c.dp(10)) }
        fun label() { head.text = (if (box.visibility == View.VISIBLE) "▾  " else "▸  ") + title }
        label()
        head.setOnClickListener {
            if (box.visibility == View.VISIBLE) { box.visibility = View.GONE; openFolds -= key } else { box.visibility = View.VISIBLE; openFolds += key }
            label()
        }
        body.addv(head); body.addv(box, bottom = c.dp(4))
    }

    private fun ghz(mhz: Double?) = mhz?.let { Fmt.n(it / 1000, 2) + " GHz" } ?: Fmt.NA

    private fun lockBands(d: SessionData) = d.locks.mapNotNull {
        when {
            it in d.scope.excluded -> ChartView.Band(it.startS, it.endS, LOCK_SHADE, "Game tự khóa ${it.capFps} FPS")
            it.kind == LockKind.THERMAL -> ChartView.Band(it.startS, it.endS, HEAT_SHADE, "Máy khóa ${it.capFps} FPS vì nóng")
            else -> null
        }
    }

    /**
     * Detected capped stretches. A game cap is left out of the yellow-line numbers, a heat cap
     * counts everywhere; a tap swaps the two when the app guessed wrong.
     */
    private fun locks(d: SessionData) {
        val c = act
        body.addv(c.sectionTitle("ĐOẠN KHÓA FPS"))
        body.addv(c.card {
            addv(c.text("Đoạn đã bỏ không tính ở dòng vàng; chạm để đổi nếu app nhận nhầm.", 12f, C.SUB))
            val inc = d.included
            for (g in d.locks) {
                val gameCap = g in d.scope.excluded
                val time = "${Fmt.clock(g.startS.toLong())}–${Fmt.clock(g.endS.toLong())} · ${Fmt.duration(g.seconds.toLong())}"
                addv(c.divider(), h = 1, top = c.dp(6))
                addv(c.hbox {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, c.dp(6), 0, c.dp(2))
                    addv(c.vbox {
                        val heat = !gameCap && g.kind == LockKind.THERMAL
                        addv(c.text(when { gameCap -> "Game tự khóa ${g.capFps} FPS"; heat -> "Máy khóa ${g.capFps} FPS vì nóng"; else -> "Khóa ${g.capFps} FPS" }, 13.5f, if (heat) C.RED else C.TEXT, bold = true))
                        addv(c.text(time + (g.tempC?.let { " · pin ${Fmt.n(it, 1)}°C" } ?: ""), 12f, C.SUB))
                    }, 0, weight = 1f)
                    addv(c.text(if (gameCap) "Đã bỏ" else "Đang tính", 12.5f, if (gameCap) C.YELLOW else C.GREEN, bold = true).apply { setPadding(c.dp(10), c.dp(6), c.dp(10), c.dp(6)); setBackgroundColor(C.CARD2) },
                        ViewGroup.LayoutParams.WRAP_CONTENT)
                    setOnClickListener {
                        val next = if (g.startS in inc) inc - g.startS else inc + g.startS
                        app.io.execute { app.store.setLockIncluded(d.meta.id, next); val nd = app.store.load(d.meta.id); act.runOnUiThread { data = nd; render() } }
                    }
                })
            }
        })
    }

    /** Tappable series chips, at most 4 per row so they never run off a phone screen. */
    private fun legend(chart: ChartView): View = act.vbox {
        for (row in chart.series.chunked(4)) addv(act.hbox {
            gravity = Gravity.CENTER
            for (s in row) {
                val chip = act.text("■ " + s.name, 12.5f, if (s.visible) s.color else C.SUB).apply { setPadding(act.dp(7), act.dp(5), act.dp(7), act.dp(5)) }
                chip.setOnClickListener { s.visible = !s.visible; chip.setTextColor(if (s.visible) s.color else C.SUB); chart.invalidate() }
                addv(chip, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        })
    }

    private fun rename() {
        val d = data ?: return
        val input = act.input(d.meta.title ?: d.meta.appLabel, numeric = false).apply { setText(d.meta.title ?: "") }
        AlertDialog.Builder(act).setTitle("Đổi tên phiên").setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                val t = input.text.toString().trim()
                app.io.execute { app.store.rename(d.meta.id, t); val nd = app.store.load(d.meta.id); act.runOnUiThread { data = nd; render() } }
            }.setNegativeButton("Hủy", null).show()
    }

    private fun confirmDelete() {
        val d = data ?: return
        AlertDialog.Builder(act).setTitle("Xóa phiên này?").setMessage("Không thể hoàn tác.")
            .setPositiveButton("Xóa") { _, _ -> app.io.execute { app.store.delete(d.meta.id); act.runOnUiThread { act.pop(); act.refresh() } } }
            .setNegativeButton("Hủy", null).show()
    }
}

/** How CPU "% sức thực" was computed in a session (1.0.17), for the report details. */
internal fun cpuMethodText(v: String): String = when {
    v.startsWith("dense") -> "Cách tính: chia mỗi lần đọc thành bước ~0,25 s, xung lấy theo lúc từng nhân bận (Chuyên sâu, $v số lần đọc). "
    v.startsWith("coarse") -> "Cách tính: xung trung bình theo thời gian của cả lần đọc (gồm cả lúc nhân nghỉ), có thể thấp hơn thực tế; chế độ Chuyên sâu chia bước nhỏ hơn. "
    else -> ""
}

/** How GPU "% sức thực" was computed in a session (1.0.17). */
internal fun gpuMethodText(v: String): String = when {
    v.startsWith("kgsl") -> "GPU bận và xung lấy từ bộ đếm của driver GPU qua quyền root (thời gian bận ở từng mức xung, $v số lần đọc): chính xác nhất."
    v.startsWith("busy") -> "Xung GPU lấy theo lúc GPU thật sự chạy (sự kiện gpu_work_period, $v số lần đọc)."
    v.startsWith("time") -> "Xung GPU là trung bình theo thời gian (máy không cho ghi sự kiện gpu_work_period), có thể thấp hơn thực tế khi GPU nghỉ ở xung thấp."
    else -> ""
}

/** Which benchmark numbers a session's "% sức thực" used (1.0.22). */
internal fun calibText(v: String): String {
    if (v.isBlank()) return "Chưa chạy benchmark hiệu chuẩn: coi hiệu năng tỉ lệ thẳng với xung. "
    val parts = ArrayList<String>()
    Regex("alpha ([0-9.]+)").find(v)?.let { parts += "hiệu năng ∝ xung^${it.groupValues[1]}" }
    if ("weights" in v) parts += "trọng số từng cụm nhân đo được"
    Regex("gpu ([0-9.]+)").find(v)?.let { parts += "xung tối đa GPU ${it.groupValues[1]} MHz" }
    return if (parts.isEmpty()) "" else "Dùng số từ benchmark hiệu chuẩn: " + parts.joinToString(", ") + ". "
}
