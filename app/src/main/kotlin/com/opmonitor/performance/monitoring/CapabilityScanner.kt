package com.opmonitor.performance.monitoring

import android.os.BatteryManager
import android.os.Build
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.adb.PrivilegedShell
import com.opmonitor.performance.core.Capability
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Validity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Probes which measurement sources actually work on this firmware (per build fingerprint) and
 * remembers the chosen GPU nodes. Every row records status + reason; nothing is assumed.
 */
class CapabilityScanner(private val app: OpmApp) {
    @Volatile var results: List<Capability> = emptyList(); private set
    @Volatile var gpuBusyNode: String? = null; private set
    @Volatile var gpuBusyFormat: String = "percent"; private set
    @Volatile var gpuClockNode: String? = null; private set
    /** kgsl is unreadable but GpuService's `dumpsys gpu --gpuwork` answers (used for GPU %). */
    @Volatile var gpuWork: Boolean = false; private set
    /** A background perfetto trace gives the GPU clock (sysfs clock node denied). */
    @Volatile var gpuPerfetto: Boolean = false; private set
    /** 1.0.27: the Thermal HAL lacks CPU or GPU temperatures and the kernel's thermal zones have them. */
    @Volatile var thermalZones: Boolean = false; private set
    @Volatile var gpuReason: String = "Chưa quét khả năng đo"; private set
    /** 1.0.33: the access the last scan ran with ([com.opmonitor.performance.adb.AdbManager.Root] name). */
    @Volatile var scannedRoot: String = ""; private set
    /** 1.0.33: kgsl gpu_clock_stats (busy µs per clock level, cumulative) and its clock table in MHz, highest first. */
    @Volatile var gpuClockStats: List<Double>? = null; private set
    /** 1.0.33: the driver's own maximum GPU clock (kgsl max_clock_mhz). */
    @Volatile var gpuMaxDriverMhz: Double? = null; private set
    @Volatile var deviceProps: Map<String, String> = emptyMap(); private set
    @Volatile var scannedAt: Long = 0; private set

    private companion object {
        /** Bumped when the scan learns a new source, so older saved results are rescanned once. */
        const val SCHEMA = 8 // 8: 1.0.33 root (kgsl clock stats, driver max clock); 7: 1.0.27 Mali/MediaTek/Exynos nodes, thermal-zone fallback; 6: 1.0.18 wider GPU clock hunt; an empty probe trace no longer rules perfetto out
    }

    init { load() }

    private fun load() {
        val js = app.prefs.capabilityJson ?: return
        if (app.prefs.capabilityFingerprint != Build.FINGERPRINT) return // firmware changed: rescan
        runCatching {
            val o = JSONObject(js)
            if (o.optInt("v", 1) != SCHEMA) return // saved by an older version: rescan
            gpuBusyNode = o.optString("gpuBusy").ifEmpty { null }
            gpuBusyFormat = o.optString("gpuFmt", "percent")
            gpuClockNode = o.optString("gpuClk").ifEmpty { null }
            gpuWork = o.optBoolean("gpuWork", false)
            gpuPerfetto = o.optBoolean("gpuPerfetto", false)
            thermalZones = o.optBoolean("tz", false)
            scannedRoot = o.optString("root", "")
            gpuClockStats = o.optJSONArray("gpuCs")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }?.takeIf { it.isNotEmpty() }
            gpuMaxDriverMhz = o.optDouble("gpuMaxDrv").takeIf { !it.isNaN() && it > 0 }
            gpuReason = o.optString("gpuReason", gpuReason)
            scannedAt = o.optLong("at")
            val arr = o.getJSONArray("caps")
            results = (0 until arr.length()).map { i ->
                val c = arr.getJSONObject(i)
                Capability(c.getString("id"), c.getString("label"), Validity.valueOf(c.getString("status")), c.getString("source"), c.getString("detail"))
            }
            val props = o.optJSONObject("props")
            if (props != null) deviceProps = props.keys().asSequence().associateWith { props.getString(it) }
        }
    }

    private fun save() {
        val arr = JSONArray()
        results.forEach { c -> arr.put(JSONObject().put("id", c.id).put("label", c.label).put("status", c.status.name).put("source", c.source).put("detail", c.detail)) }
        val o = JSONObject().put("v", SCHEMA).put("caps", arr).put("gpuBusy", gpuBusyNode ?: "").put("gpuFmt", gpuBusyFormat)
            .put("gpuWork", gpuWork).put("gpuPerfetto", gpuPerfetto).put("tz", thermalZones)
            .put("gpuClk", gpuClockNode ?: "").put("gpuReason", gpuReason).put("at", scannedAt).put("root", scannedRoot)
            .put("gpuCs", gpuClockStats?.let { JSONArray(it) } ?: JSONArray()).put("gpuMaxDrv", gpuMaxDriverMhz ?: JSONObject.NULL)
            .put("props", JSONObject(deviceProps as Map<*, *>))
        app.prefs.capabilityJson = o.toString()
        app.prefs.capabilityFingerprint = Build.FINGERPRINT
    }

    val needsScan get() = results.isEmpty()

    /** Blocking; run off the main thread. */
    fun scan(): List<Capability> {
        val out = ArrayList<Capability>()
        val adb = app.adb
        val shell = adb.connected
        fun add(id: String, label: String, st: Validity, src: String, detail: String) { out += Capability(id, label, st, src, detail) }
        fun sh(cmd: String): String? = if (!shell) null else runCatching { adb.exec(cmd, if (cmd === PrivilegedShell.PERFETTO_PROBE) 20000 else 8000) }.getOrNull()
        val noShell = "Cần kết nối Gỡ lỗi không dây"

        // device properties
        sh(PrivilegedShell.GETPROP)?.let { txt ->
            val p = GetpropParser.parse(txt)
            deviceProps = listOf("ro.product.model", "ro.product.marketname", "ro.product.device", "ro.build.display.id",
                "ro.build.version.release", "ro.build.version.oplusrom", "ro.build.version.ota", "ro.soc.model",
                "ro.build.fingerprint", "ro.board.platform").mapNotNull { k -> p[k]?.let { k to it } }.toMap()
        }

        // FPS / frame timestamps: our own activity layer must expose a FrameTracker table
        val list = sh(PrivilegedShell.SF_LIST)
        if (list == null) add("fps", "FPS (SurfaceFlinger)", if (shell) Validity.PERMISSION_DENIED else Validity.TEMP_UNAVAILABLE, "dumpsys SurfaceFlinger", if (shell) "dumpsys SurfaceFlinger thất bại" else noShell)
        else {
            val own = LayerResolver.candidates(list, app.packageName).firstOrNull()
            val lat = own?.let { l -> PrivilegedShell.sfLatency(l)?.let { sh(it) } }?.let { SfLatency.parse(it) }
            when {
                lat == null -> add("fps", "Frame timestamp", Validity.TEMP_UNAVAILABLE, "--latency", "Không tìm thấy layer để thử (mở app ở foreground rồi quét lại)")
                // Android 16 FrameTimeline only lists frames of the last 64 display frames: a
                // still screen gives an empty table, which proves nothing either way.
                lat.layerMissing -> add("fps", "Frame timestamp", Validity.TEMP_UNAVAILABLE, "--latency",
                    "Layer của app này không có khung hình gần đây (màn hình đứng yên). Sẽ biết chắc khi đo game: xem nhật ký \"Thử layer\"")
                else -> add("fps", "Frame timestamp (FPS, Frame Time, Low)", Validity.DIRECT, "dumpsys SurfaceFlinger --latency",
                    "Có timestamp hiển thị từng khung hình (${lat.rows} khung, " +
                        (if (lat.shortWindow) "FrameTimeline: chỉ giữ ~64 khung gần nhất nên đọc mỗi 0,25 s khi đo" else "FrameTracker 127 khung") +
                        "; chu kỳ làm tươi ${lat.refreshPeriodNs?.let { "%.2f ms".format(it / 1e6) } ?: "?"})")
            }
        }
        val flip = sh(PrivilegedShell.SF_FLIP)
        val flipVal = flip?.let { FlipParser.parse(it) }
        add("fps_flip", "Bộ đếm khung hợp thành (FPS dự phòng)", if (flipVal != null) Validity.ESTIMATED else if (shell) Validity.UNSUPPORTED else Validity.TEMP_UNAVAILABLE,
            "service call SurfaceFlinger 1013",
            if (flipVal != null) "Đọc được (giá trị $flipVal). Dùng khi không có timestamp từng khung: có FPS, không có 1% Low"
            else if (shell) "Không đọc được: ${flip?.trim()?.take(80) ?: "lỗi"}" else noShell)
        DiagLog.i("caps", "FPS: " + out.filter { it.id == "fps" || it.id == "fps_flip" }.joinToString(" · ") { "${it.id}=${it.status.name} (${it.detail.take(90)})" })
        add("fps_interp", "FPS render gốc vs nội suy", Validity.UNSUPPORTED, "—", "FPS hiển thị — chưa xác minh FPS render gốc (không có nguồn phân biệt khung nội suy)")

        // CPU
        val stat = sh("cat /proc/stat")
        val ps = stat?.let { ProcStat.parse(it) }
        if (ps == null) add("cpu", "CPU Usage", if (shell) Validity.PERMISSION_DENIED else Validity.TEMP_UNAVAILABLE, "/proc/stat", if (shell) "Không đọc được /proc/stat" else noShell)
        else add("cpu", "CPU Usage (tổng + từng nhân)", Validity.CALCULATED, "/proc/stat qua shell", "${ps.cores.size} nhân đang online; tính từ chênh lệch bộ đếm jiffies")
        sh(PrivilegedShell.CPU_TOPOLOGY)?.let { CpuTopologyParser.parse(it) }?.takeIf { it.isNotEmpty() }?.let { cl ->
            val prime = CpuTopologyParser.primeCluster(cl)
            add("cpu_topo", "Cụm CPU", Validity.DIRECT, "cpufreq/policy*", cl.joinToString(" · ") {
                "${if (it === prime) "Prime" else "Performance"} cpu${it.cpus.first()}–${it.cpus.last()} (tối đa ${it.maxKhz?.let { k -> "%.2f GHz".format(k / 1e6) } ?: "?"})"
            })
        } ?: add("cpu_topo", "Cụm CPU", if (shell) Validity.UNSUPPORTED else Validity.TEMP_UNAVAILABLE, "cpufreq", if (shell) "Không đọc được policy*" else noShell)

        // Culprit sources: CPU clocks, threads of a process (this app stands in for the game), pressure stalls
        val fq = sh(PrivilegedShell.CPU_FREQ)?.let { CpuFreqDump.parse(it) }
        add("cpu_freq", "Xung CPU từng cụm (tìm nguyên nhân khựng)",
            when { fq == null -> Validity.TEMP_UNAVAILABLE; fq.timeInState.isNotEmpty() -> Validity.DIRECT; fq.cur.isNotEmpty() -> Validity.ESTIMATED; else -> Validity.PERMISSION_DENIED },
            "cpufreq/policy*", when {
                fq == null -> noShell
                fq.timeInState.isNotEmpty() -> "time_in_state đọc được: xung là trung bình mỗi lần đọc. Trần xung (scaling_max_freq): " +
                    fq.cap.entries.joinToString { "policy${it.key} %.2f GHz".format(it.value / 1e6) }
                fq.cur.isNotEmpty() -> "Chỉ đọc được xung tức thời (scaling_cur_freq), không có trung bình"
                else -> "Không đọc được"
            })
        val thr = PrivilegedShell.threads(app.packageName, names = true, useStat = false)?.let { sh(it) }?.let { ThreadDump.parse(it) }
        add("threads", "CPU từng luồng của game", when { thr == null -> Validity.TEMP_UNAVAILABLE; thr.runNs.isNotEmpty() -> Validity.CALCULATED; else -> Validity.PERMISSION_DENIED },
            "/proc/<pid>/task/*/schedstat", when {
                thr == null -> noShell
                thr.runNs.isNotEmpty() -> "Thử trên chính app này: ${thr.runNs.size} luồng (${thr.names.values.take(3).joinToString()}…). 100 % = một nhân chạy kín"
                thr.pid == null -> "Không tìm thấy tiến trình để thử"
                else -> "Không đọc được schedstat; khi đo sẽ thử /proc/<pid>/task/*/stat"
            })
        val psiTotals = sh(PrivilegedShell.PSI)?.let { PsiParser.parse(it) }
        add("psi", "Áp lực CPU / RAM / bộ nhớ (PSI)", when { psiTotals == null -> Validity.TEMP_UNAVAILABLE; psiTotals.isNotEmpty() -> Validity.DIRECT; else -> Validity.UNSUPPORTED },
            "/proc/pressure/*", if (psiTotals == null) noShell else if (psiTotals.isEmpty()) "Kernel không bật PSI hoặc bị chặn" else "Đọc được: ${psiTotals.keys.joinToString()} (thời gian các tác vụ phải chờ)")

        // GPU (Adreno / kgsl)
        gpuBusyNode = null; gpuClockNode = null; gpuWork = false; gpuPerfetto = false
        val probe = sh(PrivilegedShell.PROBE_GPU)
        if (probe == null) { gpuReason = noShell; add("gpu", "GPU Usage", Validity.TEMP_UNAVAILABLE, "kgsl", noShell) }
        else {
            val sec = Sections.split(probe)
            val tried = ArrayList<String>()
            for ((path, fmt) in PrivilegedShell.GpuNodes.BUSY) {
                val txt = sec[path] ?: continue
                val second = txt.lines().filter { it.isNotBlank() }.lastOrNull() ?: ""
                val v = GpuParsers.busy(fmt, second)
                if (v != null && gpuBusyNode == null) { gpuBusyNode = path; gpuBusyFormat = fmt }
                tried += "${path.substringAfter("/sys/")}: ${if (v != null) "OK (%.0f%%)".format(v) else second.trim().take(50).ifEmpty { "trống" }}"
            }
            for (path in PrivilegedShell.GpuNodes.CLOCK) {
                val v = sec[path]?.lines()?.lastOrNull { it.isNotBlank() }?.let { GpuParsers.clockMhz(it) }
                if (v != null && gpuClockNode == null) gpuClockNode = path
            }
            // 1.0.27: Mali platform devices (named after their bus address)
            sh(PrivilegedShell.MALI_HUNT)?.let { txt ->
                val found = ArrayList<String>()
                for (line in txt.lines()) {
                    val eq = line.indexOf('='); if (eq <= 0) continue
                    val path = line.substring(0, eq).trim(); val raw = line.substring(eq + 1).trim()
                    if ('*' in path || !PrivilegedShell.GpuNodes.allowed(path)) continue
                    found += "${path.substringAfter("/sys/devices/platform/")}=${raw.take(30)}"
                    if (path.endsWith("/utilization")) { if (gpuBusyNode == null && GpuParsers.percent(raw) != null) { gpuBusyNode = path; gpuBusyFormat = "percent" } }
                    else if (gpuClockNode == null && GpuParsers.clockMhz(raw)?.let { it in 50.0..3000.0 } == true) gpuClockNode = path
                }
                tried += "mali: " + found.joinToString(", ").ifEmpty { "không có thiết bị mali" }
                DiagLog.i("caps", "Dò GPU Mali: " + found.joinToString("; ").ifEmpty { "không có" }.take(500))
            }
            // 1.0.18: look further for a clock source (devfreq devices readable by the shell, kgsl trace events)
            val hunt = sh(PrivilegedShell.GPU_HUNT)?.let { Sections.split(it) }
            if (hunt != null) {
                val nodes = GpuHunt.devfreq(hunt["DEVFREQ"] ?: "")
                if (gpuClockNode == null) gpuClockNode = nodes.firstOrNull { it.gpu && it.mhz != null && PrivilegedShell.GpuNodes.allowed(it.path) }?.path
                DiagLog.i("caps", "Dò xung GPU · devfreq: " + (nodes.joinToString("; ") { "${it.name}=${it.raw.take(40)}" }.ifEmpty { (hunt["DEVFREQ"] ?: "").trim().take(160).ifEmpty { "không có" } }).take(700))
                DiagLog.i("caps", "Dò xung GPU · sự kiện kgsl của kernel: " + (hunt["TRACEFS"] ?: "").trim().take(700).ifEmpty { "không liệt kê được" })
            }
            val work = if (gpuBusyNode == null) probeGpuWork(::sh) else null
            when {
                gpuBusyNode != null -> {
                    gpuReason = ""
                    add("gpu", "GPU Usage (${gpuFamily(gpuBusyNode!!)})", Validity.DIRECT, gpuBusyNode!!, "Bộ đếm busy của driver GPU. " + tried.joinToString("; "))
                }
                work?.first == true -> {
                    gpuWork = true; gpuReason = ""
                    add("gpu", "GPU Usage (thời gian GPU hoạt động)", Validity.CALCULATED, PrivilegedShell.GPU_WORK,
                        "SELinux chặn sysfs kgsl, nên app dùng bộ đếm thời gian GPU hoạt động theo từng app của Android " +
                            "(eBPF gpu_work_period). ${work.second} Giá trị là trung bình trượt khoảng 3 s và trễ khoảng 1 s.")
                }
                else -> {
                    gpuReason = "Không được firmware hỗ trợ hoặc không đủ quyền"
                    add("gpu", "GPU Usage", Validity.PERMISSION_DENIED, "kgsl / mali / ged / gpuwork",
                        "$gpuReason. Nút GPU: " + tried.joinToString("; ") + ". gpuwork: " + (work?.second ?: "?"))
                }
            }
            // 1.0.33 (root): busy time per clock level gives the exact busy-weighted clock
            gpuClockStats = null; gpuMaxDriverMhz = null
            sh(PrivilegedShell.KGSL_CLOCK_STATS_PROBE)?.let { Sections.split(it) }?.let { k ->
                val table = KgslClockStats.table(k["TABLE"] ?: "")
                val counts = KgslClockStats.counters(k["STATS"] ?: "")
                if (table != null && counts != null && counts.size == table.size) gpuClockStats = table
                gpuMaxDriverMhz = (k["MAX"] ?: "").trim().toDoubleOrNull()?.takeIf { it in 100.0..3000.0 }
                add("gpu_cs", "Xung GPU theo lúc GPU chạy (kgsl)", if (gpuClockStats != null) Validity.DIRECT else Validity.PERMISSION_DENIED,
                    PrivilegedShell.KGSL_CS, if (gpuClockStats != null) "Thời gian GPU bận ở từng mức xung (${table!!.size} mức, cao nhất ${table.first().toInt()} MHz)"
                        else (k["STATS"] ?: "").trim().take(80).ifEmpty { "Không đọc được" })
            }
            if (gpuClockNode != null) add("gpu_clk", "Xung GPU", Validity.DIRECT, gpuClockNode!!, "Đọc được nút xung GPU")
            else {
                val (ok, st, detail) = probePerfetto(::sh)
                gpuPerfetto = ok
                add("gpu_clk", "Xung GPU (perfetto)", st, "perfetto: power/gpu_frequency, devfreq", detail)
            }
        }

        // Thermal
        val th = sh(PrivilegedShell.THERMAL)?.let { ThermalSnapshot.parse(it) }
        // 1.0.27: kernel thermal zones for what the HAL does not report (many non-Qualcomm phones)
        thermalZones = false
        val zones = if (shell && (th == null || th.maxOfType(ThermalSnapshot.TYPE_CPU) == null || th.maxOfType(ThermalSnapshot.TYPE_GPU) == null))
            sh(PrivilegedShell.THERMAL_ZONES)?.let { ThermalZones.parse(it) } else null
        if (zones != null) {
            val extra = listOf(ThermalSnapshot.TYPE_CPU to "Nhiệt độ CPU", ThermalSnapshot.TYPE_GPU to "Nhiệt độ GPU", ThermalSnapshot.TYPE_SKIN to "Nhiệt độ vỏ máy")
                .filter { (t, _) -> th?.maxOfType(t) == null && zones.maxOfType(t) != null }
            thermalZones = extra.isNotEmpty()
            for ((t, label) in extra) add("tz_$t", "$label (thermal zone của kernel)", Validity.DIRECT, "/sys/class/thermal/thermal_zone*",
                "Thermal HAL không có loại này; lấy giá trị cao nhất của: " + zones.temps.filter { it.type == t }.joinToString { it.name }.take(200))
            if (!thermalZones) DiagLog.i("caps", "Thermal zone: không có vùng CPU/GPU nào đọc được ngoài những gì HAL đã có")
        }
        if (th == null || th.temps.isEmpty()) add("thermal", "Nhiệt độ CPU/GPU/vỏ máy", if (shell) Validity.UNSUPPORTED else Validity.TEMP_UNAVAILABLE, "thermalservice", if (shell) "Thermal HAL không trả nhiệt độ" else noShell)
        else {
            for ((type, label) in listOf(ThermalSnapshot.TYPE_CPU to "Nhiệt độ CPU", ThermalSnapshot.TYPE_GPU to "Nhiệt độ GPU", ThermalSnapshot.TYPE_SKIN to "Nhiệt độ vỏ máy")) {
                val names = th.temps.filter { it.type == type }
                add("temp_$type", label, if (names.isEmpty()) Validity.UNSUPPORTED else Validity.DIRECT, "Thermal HAL (dumpsys thermalservice)",
                    if (names.isEmpty()) "HAL không khai báo cảm biến loại này" else "Lấy giá trị cao nhất của: " + names.joinToString { it.name })
            }
        }

        // Battery (app side, documented BatteryManager properties)
        val bm = app.getSystemService(BatteryManager::class.java)
        fun prop(id: Int) = bm.getLongProperty(id).takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() }
        add("bat_temp", "Nhiệt độ pin", Validity.DIRECT, "ACTION_BATTERY_CHANGED", "Cảm biến pin (khác nhiệt độ SoC)")
        val cur = prop(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        add("bat_current", "Dòng điện pin", if (cur != null) Validity.DIRECT else Validity.UNSUPPORTED, "BATTERY_PROPERTY_CURRENT_NOW", cur?.let { "Giá trị thô hiện tại: $it" } ?: "Không hỗ trợ")
        add("bat_voltage", "Điện áp pin", Validity.DIRECT, "EXTRA_VOLTAGE", "mV theo tài liệu Android")
        val cc = prop(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        add("bat_charge", "Bộ đếm điện tích", if (cc != null && cc > 0) Validity.DIRECT else Validity.UNSUPPORTED, "BATTERY_PROPERTY_CHARGE_COUNTER", cc?.let { "$it µAh" } ?: "Không hỗ trợ")
        val en = prop(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
        add("bat_energy", "Bộ đếm năng lượng", if (en != null && en > 0) Validity.DIRECT else Validity.UNSUPPORTED, "BATTERY_PROPERTY_ENERGY_COUNTER",
            if (en != null && en > 0) "$en nWh" else "Không hỗ trợ → năng lượng được tích phân từ công suất (ước tính)")
        sh(PrivilegedShell.BATTERY_SYSFS)?.let { txt ->
            add("bat_sysfs", "power_supply/battery (đối chiếu)", if (txt.contains("voltage_now=") && !txt.contains("denied")) Validity.DIRECT else Validity.PERMISSION_DENIED,
                "/sys/class/power_supply/battery", txt.lines().filter { it.isNotBlank() }.joinToString("; ").take(300))
        }
        sh(PrivilegedShell.POWER_SUPPLIES)?.let { txt ->
            add("bat_supplies", "Nguồn điện kernel khai báo (đối chiếu)", Validity.DIRECT, "/sys/class/power_supply/*, dumpsys battery", txt.lines().filter { it.isNotBlank() }.joinToString("; ").take(500))
        }
        add("ram", "RAM hệ thống", Validity.DIRECT, "ActivityManager.MemoryInfo", "Tổng / khả dụng (RAM của riêng game: chưa hỗ trợ)")
        add("display", "Tần số quét màn hình", Validity.DIRECT, "Display.getRefreshRate", "Chỉ là Hz màn hình, KHÔNG dùng làm FPS game")
        scannedAt = System.currentTimeMillis()
        scannedRoot = app.adb.root.name
        add("root", "Quyền đọc", if (app.adb.root != com.opmonitor.performance.adb.AdbManager.Root.NONE) Validity.DIRECT else Validity.UNSUPPORTED, "su",
            app.adb.root.vi.replaceFirstChar { it.uppercase() })
        results = out
        save()
        DiagLog.i("caps", "Quét xong: GPU=${gpuBusyNode ?: if (gpuWork) "gpuwork" else "không"}, xung=${gpuClockNode ?: if (gpuPerfetto) "perfetto" else "không"}")
        out.firstOrNull { it.id == "gpu_clk" }?.let { DiagLog.i("caps", "Xung GPU: ${it.status.name} · ${it.detail.take(200)}") }
        out.firstOrNull { it.id == "gpu" }?.let { DiagLog.i("caps", "GPU: ${it.status.name} · ${it.detail.take(200)}") }
        return out
    }

    /** A 2.5 s trace: does traced_probes deliver GPU clock events or devfreq values to the shell? */
    private fun probePerfetto(sh: (String) -> String?): Triple<Boolean, Validity, String> {
        val t0 = System.nanoTime()
        val out = sh(PrivilegedShell.PERFETTO_PROBE)
        DiagLog.i("caps", "Dò xung GPU · lệnh trace thử mất %.1f s%s".format((System.nanoTime() - t0) / 1e9, if (out == null) ", không trả kết quả" else ""))
        // 1.0.20: a failed scan no longer decides anything: the engine tries the trace by itself while measuring
        if (out == null) return Triple(false, Validity.TEMP_UNAVAILABLE, "Lệnh trace thử lỗi hoặc quá thời gian. App vẫn thử chạy trace khi đo game và ghi kết quả vào nhật ký")
        val sec = Sections.split(out)
        val log = sec["LOG"]?.trim()?.replace('\n', ' ')?.take(120) ?: ""
        val size = sec["SIZE"]?.trim()?.toLongOrNull()
        val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(sec["DATA"]?.replace("\n", "") ?: "") }.getOrNull()
        if (size == null || size == 0L || bytes == null || bytes.isEmpty())
            return Triple(false, Validity.PERMISSION_DENIED, "Không tạo được trace. ${log.ifEmpty { "Không có thông báo" }}")
        val c = PerfettoGpuFreq.decode(bytes)
        val gpuKeys = c.devfreqKeys.filter { PerfettoGpuFreq.isGpuDevfreq(it) }
        val seen = c.events.entries.sortedByDescending { it.value }.joinToString { "${it.key}×${it.value}" }.ifEmpty { "không có sự kiện nào" }
        DiagLog.i("caps", "Dò xung GPU · trace thử $size byte, sự kiện: ${seen.take(600)}; devfreq: ${c.devfreqKeys.take(8).joinToString().ifEmpty { "không có" }}")
        // 1.0.18: the driver only emits a clock event when the clock CHANGES, and during the scan the
        // screen is still, so an empty trace proves nothing. The trace runs while measuring and the
        // engine reports what really arrives.
        if (c.points.isEmpty()) return Triple(true, Validity.TEMP_UNAVAILABLE,
            "Chưa thấy xung GPU trong 2,5 s lúc máy rảnh (driver chỉ báo khi xung đổi). App sẽ chạy trace khi đo game và ghi kết quả vào nhật ký. Thấy: ${seen.take(120)}")
        val lo = c.points.minOf { it.mhz }; val hi = c.points.maxOf { it.mhz }
        return Triple(true, Validity.DIRECT, "Đọc được ${c.points.size} điểm trong 2,5 s, %.0f–%.0f MHz. Nguồn: ".format(lo, hi) +
            (if (gpuKeys.isNotEmpty()) "devfreq ${gpuKeys.joinToString()} mỗi 0,5 s" else "sự kiện đổi xung của driver") +
            ". GPU sức thực: " + (if (c.periods.isNotEmpty()) "có ${c.periods.size} sự kiện gpu_work_period → xung lấy theo lúc GPU chạy"
                else "không có sự kiện gpu_work_period (máy chặn hoặc GPU không có việc lúc quét) → xung trung bình theo thời gian") +
            ". Khi đo, app chạy một trace nền nhẹ (chỉ đọc, không chỉnh gì) và xóa nó khi dừng.")
    }

    /** Two dumps 1.2 s apart: (usable, detail for the scan row). */
    private fun probeGpuWork(sh: (String) -> String?): Pair<Boolean, String> {
        val t0 = System.nanoTime()
        val a = sh(PrivilegedShell.GPU_WORK)?.let { GpuWorkDump.parse(it) } ?: return false to "lệnh lỗi"
        if (a.unavailable != null) return false to a.unavailable
        Thread.sleep(1200)
        val t1 = System.nanoTime()
        val b = sh(PrivilegedShell.GPU_WORK)?.let { GpuWorkDump.parse(it) }
        val tr = GpuWorkTracker()
        tr.update(a, t0)
        val pct = b?.let { tr.update(it, t1) }
        return true to "${a.activeNs.size} UID có dữ liệu; thử 1,2 s: ${pct?.let { "%.0f%%".format(it) } ?: "chưa tính được"}."
    }
}

/** Output of [PrivilegedShell.GPU_HUNT]'s devfreq part: lines "/sys/class/devfreq/<name>/cur_freq=<value or error>". */
internal fun gpuFamily(path: String) = when {
    "kgsl" in path -> "Adreno"
    "mali" in path -> "Mali"
    "/ged/" in path -> "MediaTek GED"
    else -> "driver GPU"
}

object GpuHunt {
    class Node(val path: String, val name: String, val raw: String, val mhz: Double?, val gpu: Boolean)

    fun devfreq(text: String): List<Node> = text.lineSequence().mapNotNull { line ->
        val l = line.trim()
        val eq = l.indexOf("/cur_freq=")
        if (!l.startsWith("/sys/class/devfreq/") || eq < 0) return@mapNotNull null
        val path = l.substring(0, eq + "/cur_freq".length)
        val name = path.removePrefix("/sys/class/devfreq/").removeSuffix("/cur_freq")
        if (name == "*") return@mapNotNull null // the glob matched nothing
        val raw = l.substring(eq + "/cur_freq=".length).trim()
        val mhz = raw.toLongOrNull()?.let { PerfettoGpuFreq.toMhz(it) }?.takeIf { it in 50.0..3000.0 }
        Node(path, name, raw, mhz, PerfettoGpuFreq.isGpuDevfreq(name))
    }.toList()
}
