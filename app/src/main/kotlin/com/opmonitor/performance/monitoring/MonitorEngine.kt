package com.opmonitor.performance.monitoring

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.adb.PrivilegedShell
import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.analysis.SmoothTarget
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Fmt

/** What the UI and overlay show while monitoring (immutable snapshot, published ~2x/s). */
data class LiveSnapshot(
    val running: Boolean,
    val adbConnected: Boolean,
    val pkg: String?,
    val label: String?,
    val recording: Boolean,
    val sessionSeconds: Int,
    val fps: Double?,
    val frameTimeMs: Double?,
    val low1Recent: Double?,
    val fpsStatus: String,
    val sys: SysMetrics,
    val recentFps: List<Double?>,
    val recentFrameTimes: FloatArray,
    val layer: String?,
    /** Size the game renders at (SurfaceFlinger source crop), when known. */
    val renderSize: RenderSize? = null,
    /** Outcome of the last measurement (saved / too short / nothing measured), set when it stops. */
    val note: String? = null,
    /** Smoothness target of the running session (1.0.28: from its first minute so far); null = not enough seconds yet. */
    val smoothTarget: Int? = null,
)

/**
 * Sampling loop (one background HandlerThread). Each tick sends ONE whitelisted shell script
 * over ADB (frame timestamps + /proc/stat + GPU node + thermal when due) and reads app-side
 * metrics directly.
 *
 * One run (start → stop, i.e. two taps on the overlay) records one session: the first app that
 * comes to the foreground is measured, no app has to be chosen. Leaving it pauses the session;
 * being away longer than [PAUSE_GRACE_NS] ends it, saves it and stops the run.
 */
class MonitorEngine(private val app: OpmApp) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile var running = false; private set
    /** The 1-minute benchmark is running: no measurement and no background trace meanwhile. */
    @Volatile var benchRunning = false
    /** What the last benchmark measured for "% sức thực" (null = never run or cleared). */
    @Volatile var calibration: com.opmonitor.performance.benchmark.Calibration? = com.opmonitor.performance.benchmark.Calibration.parse(app.prefs.benchJson); private set
    fun reloadCalibration() { calibration = com.opmonitor.performance.benchmark.Calibration.parse(app.prefs.benchJson) }
    /** "alpha 0.85, weights, gpu 1100" for the session record; "" without a benchmark. */
    fun calibrationNote(): String = calibration?.let { c ->
        listOfNotNull(c.alpha?.let { "alpha %.2f".format(java.util.Locale.US, it) }, c.weights?.let { "weights" }, c.gpuMaxMhz?.let { "gpu %.0f".format(java.util.Locale.US, it) }).joinToString(", ")
    } ?: ""
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<(LiveSnapshot) -> Unit>()

    private val appSide = AppSideCollectors(app)
    private val cpu = CpuUsageTracker()
    private var topologyLoaded = false
    private var lastFgCheckNs = 0L
    private var fgPkg: String? = null
    private var recorder: SessionRecorder? = null
    private var lastSys = SysMetrics(0)
    private var lastThermal: ThermalSnapshot? = null
    private var lastReconnectTryNs = 0L
    private var homePackages: Set<String> = emptySet()
    @Volatile var latest: LiveSnapshot? = null; private set
    @Volatile private var stopping = false
    private var sessionsThisRun = 0
    private var note: String? = null

    private companion object {
        const val PAUSE_GRACE_NS = 30_000_000_000L
    }

    val batteryModel get() = appSide.battery

    private val gpuWork = GpuWorkTracker()
    private val freq = CpuFreqTracker()
    private val cpuSteps = CpuLoadSampler()
    private val threads = ThreadCpuTracker()
    private val psi = PsiTracker()
    /** 1.0.33 (root): kgsl busy time per clock level between two system reads. */
    private var kgslCs: KgslClockStats.Tracker? = null
    private var kgslTable: List<Double>? = null
    private var culpritsLogged = false
    private var cpuLoadLogged = false
    private var gpuPeriodsLogged = false
    /** How "% sức thực" was computed during the current session (saved with it). */
    val loadMethod = LoadMethodCounter()
    private var culpritRounds = 0
    private var gpuWorkLogged = false
    // GPU clock through a background perfetto trace (when sysfs is denied)
    private val gpuTrace = PerfettoTraceReader()
    @Volatile private var perfettoOn = false
    private var perfettoTriedNs = 0L
    @Volatile private var perfettoFails = 0
    @Volatile private var perfettoStartNs = 0L
    @Volatile private var lastTraceReadNs = 0L
    private var firstPointLogged = false
    private var perfettoLogged = false
    private var perfettoEmptyLogged = false
    private var gameUid: Long? = null
    private var lastSysNs = 0L
    private var lastThermalNs = 0L
    /**
     * Set once a `--latency` dump comes from FrameTimeline (Android 16), which keeps only the last
     * 64 display frames (~0.5 s at 120 Hz). Frame polls then run every 250 ms so that consecutive
     * dumps overlap and no frame is lost; system metrics keep their own, slower period.
     */
    @Volatile private var shortFrameWindow = false

    /** "Chuyên sâu": light CPU reads between system reads, for the busy-weighted CPU clock (1.0.17). */
    private val denseCpu get() = app.prefs.samplingMode == 2
    private val baseIntervalMs get() = when (app.prefs.samplingMode) { 0 -> 1000L; 2 -> 250L; else -> 500L }
    private val intervalMs get() = if (shortFrameWindow && recorder?.pausedSinceNs == null && recorder != null) minOf(baseIntervalMs, 250L) else baseIntervalMs
    private val sysPeriodMs get() = baseIntervalMs * 2
    private val thermalPeriodMs get() = baseIntervalMs * (if (app.prefs.samplingMode == 2) 8 else 4)

    fun addListener(l: (LiveSnapshot) -> Unit) { synchronized(listeners) { if (l !in listeners) listeners += l }; latest?.let { s -> main.post { l(s) } } }
    fun removeListener(l: (LiveSnapshot) -> Unit) { synchronized(listeners) { listeners -= l } }

    fun start() {
        if (running || benchRunning) return
        // A stop is still flushing the previous session on the sampler thread: start right after.
        if (stopping) { main.postDelayed({ start() }, 150); return }
        running = true
        sessionsThisRun = 0; note = null; fgPkg = null
        homePackages = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
        val override = app.prefs.powerFactorOverride
        appSide.battery.override = if (override == 0) null else override.toDouble()
        val t = HandlerThread("opm-sampler", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        thread = t
        handler = Handler(t.looper).also { it.post(::tick) }
        DiagLog.i("engine", "Bắt đầu theo dõi (chế độ ${app.prefs.samplingMode})")
    }

    fun stop(reason: String = "bấm dừng") {
        if (!running) return
        running = false
        val h = handler ?: return
        val t = thread
        stopping = true
        h.post {
            endSession(reason)
            // 1.0.21: the trace keeps running while the overlay is shown (see prewarmTrace), so the
            // next session has the GPU clock from its first second; releaseTrace() stops it
            if (note == null) note = "Chưa đo được ứng dụng nào"
            publish()
            t?.quitSafely()
            if (thread === t) { thread = null; handler = null }
            stopping = false
        }
    }

    // ------------------------------------------------------------------------------------------

    private fun tick() {
        if (!running) return
        val t0 = SystemClock.uptimeMillis()
        try { doTick() } catch (e: Throwable) { DiagLog.e("engine", "Lỗi vòng đo", e) }
        val delay = (intervalMs - (SystemClock.uptimeMillis() - t0)).coerceAtLeast(50)
        handler?.postDelayed(::tick, delay)
    }

    /** System screens that appear in front of games briefly and are never worth a session. */
    private val systemOverlays = setOf(
        "com.android.systemui", "com.android.settings", "com.google.android.permissioncontroller",
        "com.android.permissioncontroller", "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.android.intentresolver", "com.google.android.gms",
    )

    /** The user started the run on purpose, so any real app counts; only shells and system UI do not. */
    private fun isEligible(pkg: String): Boolean =
        pkg != app.packageName && pkg !in homePackages && pkg !in systemOverlays

    fun isGame(pkg: String): Boolean = runCatching {
        val ai = app.packageManager.getApplicationInfo(pkg, 0)
        @Suppress("DEPRECATION")
        ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }.getOrDefault(false)

    fun labelOf(pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)).toString()
    }.getOrDefault(pkg)

    private fun detectForeground(): String? {
        if (appSide.hasUsageAccess()) runCatching { appSide.foregroundFromUsageStats() }.getOrNull()?.let { return it }
        if (app.adb.connected) runCatching { return ForegroundParser.parse(app.adb.exec(PrivilegedShell.FOREGROUND, 4000)) }
        return null
    }

    private fun doTick() {
        val now = System.nanoTime()
        val interactive = appSide.interactive()
        val adbOk = app.adb.connected

        if (!adbOk && app.prefs.paired && now - lastReconnectTryNs > 8_000_000_000L) {
            lastReconnectTryNs = now
            app.adb.connectAsync()
        }
        if (adbOk && !topologyLoaded) {
            runCatching {
                cpu.clusters = CpuTopologyParser.parse(app.adb.exec(PrivilegedShell.CPU_TOPOLOGY))
                cpu.prime = CpuTopologyParser.primeCluster(cpu.clusters)
                topologyLoaded = cpu.clusters.isNotEmpty()
                DiagLog.i("engine", "Cụm CPU: " + cpu.clusters.joinToString { "policy${it.policy}=${it.cpus}@${it.maxKhz}kHz" })
            }
        }

        // --- foreground app / session switching (every 2 s) ---
        if (now - lastFgCheckNs >= 2_000_000_000L) {
            lastFgCheckNs = now
            val fg = if (interactive) detectForeground() else fgPkg
            if (fg != null) handleForeground(fg, now)
        }
        val rec = recorder
        if (rec != null && !interactive) rec.markScreenOff(now)

        // --- layer resolution when needed ---
        if (rec != null && rec.pausedSinceNs == null && adbOk && interactive) {
            val stale = rec.layer == null || rec.frames.lastLayerMissing ||
                (now - rec.lastFrameSeenNs > 3_000_000_000L && now - rec.lastResolveNs > 3_000_000_000L)
            val retryNs = if (rec.layer == null && rec.resolveAttempts >= 3) 10_000_000_000L else 1_500_000_000L
            if (stale && now - rec.lastResolveNs > retryNs) resolveLayer(rec, now)
        }

        // --- the game's render size: 5 s after its layer is known, then once a minute ---
        if (rec != null && rec.pausedSinceNs == null && adbOk && interactive && rec.layer != null && rec.renderReadFails < 3 &&
            now - rec.lastResolveNs > 5_000_000_000L && now - rec.lastRenderReadNs > (if (rec.renderSize == null) 10_000_000_000L else 60_000_000_000L))
            readRenderSize(rec, now)

        // --- one combined shell round trip ---
        // Time-based so the system period stays the same when frame polls speed up.
        val slackNs = intervalMs * 500_000L
        val sysTick = now - lastSysNs >= sysPeriodMs * 1_000_000L - slackNs
        if (sysTick) lastSysNs = now
        val thermalTick = !sysTick && now - lastThermalNs >= thermalPeriodMs * 1_000_000L - slackNs
        if (thermalTick) lastThermalNs = now
        var metrics = lastSys.copy(tNs = now)
        // 1.0.20: tried whatever the scan said (its test trace can fail or time out); given up after 3 failed starts
        // a trace left unread for minutes (overlay shown, nothing measured) is restarted instead of read back in one piece
        if (perfettoOn && adbOk && interactive && lastTraceReadNs != 0L && System.nanoTime() - lastTraceReadNs > 300_000_000_000L) perfettoOn = false
        if (adbOk && interactive && !perfettoOn && perfettoFails < 3 && app.caps.gpuClockNode == null &&
            (perfettoTriedNs == 0L || System.nanoTime() - perfettoTriedNs > 10_000_000_000L)) startPerfetto()
        if (adbOk && interactive) {
            val active = rec != null && rec.pausedSinceNs == null
            val layer = if (active) rec!!.layer else null
            val useGpuWork = sysTick && app.caps.gpuBusyNode == null && app.caps.gpuWork
            val threadCmd = if (sysTick && active) PrivilegedShell.threads(rec!!.pkg, threads.wantNames, threads.useStat) else null
            val script = PrivilegedShell.tick(layer, sysTick, if (sysTick) app.caps.gpuBusyNode else null,
                if (sysTick) app.caps.gpuClockNode else null, thermalTick, flips = active, gpuWork = useGpuWork,
                culprits = sysTick, threads = threadCmd,
                gpuFreqOffset = if (sysTick && perfettoOn) gpuTrace.offset else null,
                cpuLite = !sysTick && denseCpu && topologyLoaded, thermalZones = app.caps.thermalZones,
                gpuClockStats = sysTick && app.caps.gpuClockStats != null)
            if (script.isNotEmpty()) {
                val pollNs = System.nanoTime()
                val out = runCatching { app.adb.exec(script, 6000) }
                if (out.isFailure) {
                    rec?.frames?.pollFailed(); rec?.let { it.pollFailures++ }
                } else {
                    val sec = Sections.split(out.getOrThrow())
                    if (rec != null && active) sec["FLIP"]?.let { FlipParser.parse(it) }?.let { rec.flips.add(pollNs, it) }
                    if (rec != null && layer != null) {
                        val lat = SfLatency.parse(sec["SF"] ?: "")
                        if (lat.shortWindow && !shortFrameWindow) {
                            shortFrameWindow = true
                            DiagLog.i("engine", "SurfaceFlinger dùng FrameTimeline (${lat.rows} khung/lần đọc): đọc khung mỗi 250 ms khi đo")
                        }
                        if (lat.slots > 0) rec.frameWindow = if (lat.shortWindow) "FrameTimeline" else "FrameTracker"
                        val before = rec.frames.count
                        rec.frames.ingest(lat, pollNs, false)
                        rec.pollOk++
                        if (rec.frames.count > before) rec.lastFrameSeenNs = now
                    }
                    if (!sysTick && sec.containsKey("LSTAT"))
                        cpuSteps.add(ProcStat.parse(sec["LSTAT"] ?: ""), CpuFreqDump.parse(sec["LFREQ"] ?: "").timeInState, cpu.clusters)
                    if (sysTick) metrics = applyCulprits(applyShellSys(metrics, sec, pollNs, active), sec, pollNs, active)
                    sec["THERMAL"]?.let { txt ->
                        val hal = ThermalSnapshot.parse(txt)
                        // 1.0.27: kernel thermal zones fill in the types the HAL does not report
                        val zones = sec["TZONES"]?.let { ThermalZones.parse(it) }
                        lastThermal = if (zones == null) hal else ThermalSnapshot(hal.status, hal.temps + zones.temps.filter { z -> hal.temps.none { it.type == z.type } })
                    }
                }
            }
        } else if (!adbOk) {
            metrics = metrics.copy(cpuTotal = null, cpuCores = null, cpuPrime = null, cpuPerf = null, gpu = null, gpuMhz = null,
                cpuNote = "Chưa kết nối gỡ lỗi không dây", gpuNote = "Chưa kết nối gỡ lỗi không dây",
                freqPrimeMhz = null, freqPerfMhz = null, capPrimeMhz = null, threadPct = null, threadName = null, gameCpuPct = null,
                psiCpuMs = null, psiMemMs = null, psiIoMs = null, gpuLoadPct = null, gpuGamePct = null,
                cpuLoadPct = null, cpuLoadPrime = null, cpuLoadPerf = null)
            freq.reset(); threads.reset(); psi.reset(); cpuSteps.reset(); kgslCs?.reset()
            // the trace keeps running on the phone; it is restarted (old one killed) after reconnecting
            if (perfettoOn) { perfettoOn = false; perfettoTriedNs = 0L; gpuTrace.reset() }
        }
        lastThermal?.let { th ->
            metrics = metrics.copy(tempCpu = th.maxOfType(ThermalSnapshot.TYPE_CPU), tempGpu = th.maxOfType(ThermalSnapshot.TYPE_GPU),
                tempSkin = th.maxOfType(ThermalSnapshot.TYPE_SKIN), thermalStatus = th.status ?: metrics.thermalStatus)
        }
        if (!adbOk) metrics = metrics.copy(tempCpu = null, tempGpu = null, tempSkin = null)

        // --- app-side metrics ---
        if (sysTick) metrics = applyAppSide(metrics, now)
        lastSys = metrics
        rec?.addMetrics(metrics)
        rec?.finalizeSeconds(now)
        rec?.pausedSinceNs?.let { if (now - it > PAUSE_GRACE_NS) { endSession("rời ứng dụng quá 30 giây"); stop("rời ứng dụng") } }
        publish()
    }

    private fun applyShellSys(m0: SysMetrics, sec: Map<String, String>, pollNs: Long, active: Boolean): SysMetrics {
        var m = m0
        gpuWork.focusUid = if (active) gameUid else null
        sec["STAT"]?.let { txt ->
            val r = cpu.update(txt)
            m = if (r != null) m.copy(cpuTotal = r.total, cpuCores = r.cores, cpuPrime = r.prime, cpuPerf = r.perf,
                primeCores = cpu.prime?.cpus ?: emptyList(), cpuNote = null)
            else m.copy(cpuNote = "Đang khởi tạo bộ đếm CPU")
        } ?: run { m = m.copy(cpuTotal = null, cpuCores = null, cpuPrime = null, cpuPerf = null, cpuNote = "Không đọc được /proc/stat") }
        val node = app.caps.gpuBusyNode
        if (node != null) {
            val txt = sec["GPU"] ?: ""
            val v = GpuParsers.busy(app.caps.gpuBusyFormat, txt)
            m = m.copy(gpu = v, gpuNote = if (v == null) "Không đọc được ${node.substringAfterLast('/')}: ${txt.trim().take(60)}" else null)
        } else if (app.caps.gpuWork) {
            val d = sec["GPUWORK"]?.let { GpuWorkDump.parse(it) }
            val v = d?.let { gpuWork.update(it, pollNs) }
            m = m.copy(gpu = v, gpuNote = when {
                d == null -> "Không đọc được dumpsys gpu"
                d.unavailable != null -> "dumpsys gpu: ${d.unavailable}"
                v == null -> "Đang khởi tạo bộ đếm GPU"
                else -> null
            })
            if (!gpuWorkLogged && d != null) {
                if (v != null || d.unavailable != null) gpuWorkLogged = true
                if (gpuWorkLogged) DiagLog.i("engine", "GPU (gpuwork): ${d.unavailable ?: "${d.activeNs.size} UID, %.0f%%".format(v)}")
            }
        } else m = m.copy(gpu = null, gpuNote = app.caps.gpuReason)
        m = m.copy(gpuMhz = sec["GPUCLK"]?.let { GpuParsers.clockMhz(it) })
        // 1.0.33 (root): exact busy % over the whole interval and the clock while busy, from kgsl counters
        var cs: KgslClockStats.Window? = null
        val table = app.caps.gpuClockStats
        if (table != null) {
            val tr = kgslCs?.takeIf { kgslTable == table } ?: KgslClockStats.Tracker(table).also { kgslCs = it; kgslTable = table }
            cs = sec["GPUCS"]?.let { KgslClockStats.counters(it) }?.let { tr.update(it, pollNs, gpuMaxMhz()?.first) }
            cs?.busyPct?.let { m = m.copy(gpu = it, gpuNote = null) }
            m = m.copy(gpuCapMhz = sec["GPUTL"]?.trim()?.toIntOrNull()?.let { table.getOrNull(it) })
        }
        return applyGpuClock(m, sec, active, cs?.busyMhz)
    }

    /** GPU clock (sysfs or perfetto), the GPU's share of its full capacity and the game's own GPU time. */
    private fun applyGpuClock(m0: SysMetrics, sec: Map<String, String>, active: Boolean, kgslBusyMhz: Double? = null): SysMetrics {
        var m = m0
        var busyMhz: Double? = kgslBusyMhz
        if (perfettoOn) {
            val txt = sec["GPUFREQ"]
            if (txt != null) lastTraceReadNs = System.nanoTime()
            // 1.0.21: perfetto creates the file at its first write (up to ~1 s after starting), so a
            // missing file only counts once the trace is 5 s old
            if (txt != null && !gpuTrace.ingest(txt) && System.nanoTime() - perfettoStartNs > 5_000_000_000L) {
                DiagLog.i("engine", "Xung GPU (perfetto): tệp trace đã mất, sẽ chạy lại sau 10 s")
                perfettoOn = false; perfettoTriedNs = System.nanoTime(); gpuTrace.reset()
            }
            if (!firstPointLogged && gpuTrace.points > 0) {
                firstPointLogged = true
                DiagLog.i("engine", "Xung GPU (perfetto): điểm xung đầu tiên sau %.0f s kể từ khi chạy trace".format((System.nanoTime() - perfettoStartNs) / 1e9))
            }
            // gpuwork averages ~3 s and trails ~1 s; the trace reaches the file within ~1–2 s
            val boot = SystemClock.elapsedRealtimeNanos()
            if (m.gpuMhz == null && perfettoOn) {
                m = m.copy(gpuMhz = gpuTrace.tracker.avgMhz(boot - 4_000_000_000L, boot - 1_000_000_000L))
            }
            if (perfettoOn && busyMhz == null) busyMhz = gpuTrace.periods.busyWeightedMhz(boot - 4_000_000_000L, boot - 1_000_000_000L, gpuTrace.tracker)
            if (!gpuPeriodsLogged && perfettoOn && gpuTrace.points > 0 && culpritRounds >= 5) {
                gpuPeriodsLogged = true
                DiagLog.i("engine", "GPU sức thực: " + if (gpuTrace.periods.total > 0)
                    "xung theo lúc GPU chạy (${gpuTrace.periods.total} sự kiện gpu_work_period, lệch đồng hồ ${gpuTrace.periods.offsetNs()?.let { "%.2f s".format(it / 1e9) } ?: "?"})"
                    else "không có sự kiện gpu_work_period trong trace → dùng xung trung bình theo thời gian (cách cũ)")
            }
            // 1.0.18: the scan cannot tell whether clock events arrive (none while the screen is still),
            // so say once, after ~30 s of a running game, what the trace really holds
            if (!perfettoEmptyLogged && gpuTrace.points == 0 && active && culpritRounds >= 30) {
                perfettoEmptyLogged = true
                DiagLog.i("engine", "Xung GPU (perfetto): chưa có điểm xung nào sau $culpritRounds lần đọc khi đang đo. Trace ${gpuTrace.offset} byte, sự kiện: " +
                    gpuTrace.events.entries.sortedByDescending { it.value }.joinToString { "${it.key}×${it.value}" }.take(500).ifEmpty { "không có" } +
                    "; devfreq: " + gpuTrace.devfreqKeys.take(8).joinToString().ifEmpty { "không có" })
            }
            if (!perfettoLogged && gpuTrace.points > 0) {
                perfettoLogged = true
                DiagLog.i("engine", "Xung GPU (perfetto): ${gpuTrace.points} điểm, devfreq: " +
                    (gpuTrace.devfreqKeys.filter { PerfettoGpuFreq.isGpuDevfreq(it) }.joinToString().ifEmpty { "không (chỉ sự kiện đổi xung)" }))
            }
        }
        m.gpuMhz?.let { mhz -> if (mhz > app.prefs.gpuMaxSeenMhz && mhz < 3000) app.prefs.gpuMaxSeenMhz = Math.ceil(mhz).toInt() }
        val max = gpuMaxMhz()?.first
        // 1.0.17: the clock while the GPU was busy (work periods) when the trace has them, else the time average
        val clk = busyMhz ?: m.gpuMhz
        val load = if (m.gpu != null && clk != null && max != null) (m.gpu!! * clk / max).coerceIn(0.0, 100.0) else null
        if (load != null) { if (busyMhz != null) loadMethod.gpuWeighted++ else loadMethod.gpuWall++; if (kgslBusyMhz != null) loadMethod.gpuKgsl++ }
        return m.copy(gpuLoadPct = load, gpuGamePct = if (gpuWork.focusUid != null && m.gpu != null) gpuWork.focusPct else null)
    }

    /**
     * Maximum GPU clock and where it comes from: the highest clock seen on this phone, or the SoC
     * table (an estimate) while nothing higher has been seen.
     */
    fun gpuMaxMhz(): Pair<Double, String>? {
        val table = GpuMaxClock.forSoc(app.caps.deviceProps["ro.soc.model"] ?: com.opmonitor.performance.core.Compat.socModel())
        val seen = maxOf(gpuTrace.tracker.maxSeenMhz ?: 0.0, app.prefs.gpuMaxSeenMhz.toDouble())
        // 1.0.22: the benchmark drove the GPU flat out, so its highest clock is a measured maximum
        // 1.0.33 (root): the driver states its own maximum
        app.caps.gpuMaxDriverMhz?.let { return it to "driver GPU (kgsl)" }
        val bench = calibration?.gpuMaxMhz
        if (bench != null && bench >= seen) return bench to "đo bằng benchmark"
        return when {
            seen > 0 && (table == null || seen >= table) -> seen to "cao nhất đã thấy trên máy"
            table != null -> table to "bảng SoC (ước tính)"
            else -> null
        }
    }

    @Synchronized private fun startPerfetto() {
        if (perfettoOn) return
        perfettoTriedNs = System.nanoTime()
        val out = runCatching { app.adb.exec(PrivilegedShell.PERFETTO_START, 8000) }.getOrElse { "lỗi: ${it.message}" }
        val pid = Regex("PID (\\d+)").find(out)?.groupValues?.get(1)
        // 1.0.19: the pid is only needed to stop the trace; a growing trace file is what matters
        val file = Regex("FILE (\\d+)").find(out)?.groupValues?.get(1)
        gpuTrace.reset()
        perfettoStartNs = System.nanoTime(); lastTraceReadNs = perfettoStartNs; firstPointLogged = false
        perfettoOn = pid != null || file != null
        if (perfettoOn) perfettoFails = 0 else if (++perfettoFails == 3) DiagLog.i("engine", "Xung GPU: thôi thử perfetto sau 3 lần không chạy được (mở lại app để thử lại)")
        DiagLog.i("engine", when {
            pid != null -> "Xung GPU: chạy perfetto nền (pid $pid, tệp ${file ?: "chưa có"} byte)"
            file != null -> "Xung GPU: perfetto nền đang ghi ($file byte) nhưng không lấy được pid: ${out.trim().take(160).replace('\n', ' ')}"
            else -> "Xung GPU: không chạy được perfetto: ${out.trim().take(300).replace('\n', ' ')}"
        })
    }

    /**
     * 1.0.21, called when the overlay is shown: start the GPU clock trace before the first tap, so
     * that a session has clock data from its first second (the driver only reports clock CHANGES,
     * and a trace started with the session knows nothing until the first change). Blocking: io thread.
     */
    fun prewarmTrace() {
        if (running || benchRunning || !app.adb.connected || app.caps.gpuClockNode != null || perfettoFails >= 3) return
        runCatching { startPerfetto() }
    }

    /** Called when the overlay goes away: stop the background trace unless a measurement is running. Blocking: io thread. */
    fun releaseTrace() { if (!running) stopPerfetto() }

    @Synchronized private fun stopPerfetto() {
        if (!perfettoOn) return
        perfettoOn = false
        if (app.adb.connected) runCatching { app.adb.exec(PrivilegedShell.PERFETTO_STOP, 4000) }
        gpuTrace.reset()
    }

    /** Max clocks (MHz) of the prime and the other cluster, saved with each session for the culprit analysis. */
    fun clusterMaxMhz(): Pair<Double?, Double?> {
        val prime = cpu.prime
        val perf = cpu.clusters.filter { it !== prime }.maxByOrNull { it.maxKhz ?: -1 }
        return prime?.maxKhz?.let { it / 1000.0 } to perf?.maxKhz?.let { it / 1000.0 }
    }

    /** CPU clocks, the game's threads and pressure stalls: what a late frame waited for. */
    private fun applyCulprits(m: SysMetrics, sec: Map<String, String>, pollNs: Long, active: Boolean): SysMetrics {
        val freqDump = sec["FREQ"]?.let { CpuFreqDump.parse(it) }
        val clocks = freqDump?.let { freq.update(it) } ?: emptyList()
        // the system read closes the last step of the period
        cpuSteps.add(sec["STAT"]?.let { ProcStat.parse(it) }, freqDump?.timeInState ?: emptyMap(), cpu.clusters)
        val period = cpuSteps.take()
        val prime = cpu.prime
        val perf = cpu.clusters.filter { it !== prime }.maxByOrNull { it.maxKhz ?: -1 }
        val primeClk = prime?.let { p -> clocks.firstOrNull { it.policy == p.policy } }
        val perfClk = perf?.let { p -> clocks.firstOrNull { it.policy == p.policy } }
        val pr = sec["PSI"]?.let { psi.update(PsiParser.parse(it), pollNs) }
        if (!active) threads.reset()
        val cores = cpu.clusters.sumOf { it.cpus.size }.takeIf { it > 0 } ?: m.cpuCores?.size ?: 8
        val th = if (active) sec["THREADS"]?.let { threads.update(ThreadDump.parse(it), pollNs, cores) } else null
        if (active) culpritRounds++
        if (!culpritsLogged && culpritRounds >= 3) {
            culpritsLogged = true
            DiagLog.i("engine", "Nguồn nghi phạm: xung ${if (clocks.any { it.avgMhz != null }) "OK" else "không đọc được"}, " +
                "luồng game ${th?.let { "OK (${it.threads} luồng${if (threads.useStat) ", stat" else ""})" } ?: "không đọc được: " + (sec["THREADS"]?.trim()?.take(60) ?: "?")}, " +
                "PSI ${if (pr != null) "OK" else "không đọc được: " + (sec["PSI"]?.trim()?.take(60) ?: "?")}")
        }
        // several steps (Chuyên sâu): each core's clock weighted by its busy time; one step = the old time average
        val dense = period.steps >= 2 && period.coreMhz.isNotEmpty()
        val load = CpuLoadCalc.compute(m.cpuCores, cpu.clusters, prime, clocks, if (dense) period.coreMhz else null, calibration?.alpha, calibration?.weights)
        if (load.chip != null) { if (dense) loadMethod.cpuDense++ else loadMethod.cpuCoarse++ }
        if (!cpuLoadLogged && culpritRounds >= 3) {
            cpuLoadLogged = true
            DiagLog.i("engine", "CPU sức thực: " + (load.chip?.let { "%.0f%% (Prime %s, Perf %s)".format(it, load.prime?.let { v -> "%.0f%%".format(v) } ?: "?", load.perf?.let { v -> "%.0f%%".format(v) } ?: "?") }
                ?: "không tính được (thiếu xung hoặc cpuinfo_max_freq)") + ", " +
                (if (dense) "chia ${period.steps} bước/lần đọc, xung theo lúc nhân bận" else if (denseCpu) "Chuyên sâu nhưng không chia bước được (thiếu time_in_state?) → xung trung bình" else "xung trung bình theo thời gian"))
        }
        return m.copy(cpuLoadPct = load.chip, cpuLoadPrime = load.prime, cpuLoadPerf = load.perf,
            freqPrimeMhz = primeClk?.avgMhz, freqPerfMhz = perfClk?.avgMhz, capPrimeMhz = primeClk?.capMhz,
            threadPct = th?.topPct, threadName = th?.topName, gameCpuPct = th?.gamePctOfAll,
            psiCpuMs = pr?.cpuMs, psiMemMs = pr?.memMs, psiIoMs = pr?.ioMs)
    }

    private fun applyAppSide(m: SysMetrics, now: Long): SysMetrics {
        val b = appSide.readBattery(now)
        val cal = appSide.battery.calibration()
        val p = appSide.battery.powerW(b.sample, cal)
        val ma = appSide.battery.currentMa(b.sample.currentRaw, cal.currentUnitIsMicroAmp, cal.dischargeIsNegative)
        val (used, total) = runCatching { appSide.ram() }.getOrDefault(Double.NaN to Double.NaN)
        return m.copy(tempBattery = b.tempC, powerW = p, currentMa = ma, voltageV = b.sample.voltageMv?.let { it / 1000.0 },
            batteryPct = b.pct, charging = b.charging,
            ramUsedMb = used.takeIf { !it.isNaN() }, ramTotalMb = total.takeIf { !it.isNaN() },
            thermalStatus = m.thermalStatus ?: runCatching { appSide.thermalStatus() }.getOrNull(),
            refreshHz = appSide.refreshHz())
    }

    private fun handleForeground(fg: String, now: Long) {
        val rec = recorder
        if (fg == fgPkg) {
            if (rec != null && rec.pausedSinceNs != null && rec.pkg == fg) { rec.pausedSinceNs = null; rec.layer = null }
            return
        }
        fgPkg = fg
        if (rec != null) {
            // The session belongs to the app it started with: another app only pauses it.
            if (rec.pkg == fg) { rec.pausedSinceNs = null; rec.layer = null }
            else if (rec.pausedSinceNs == null) rec.pausedSinceNs = now
            return
        }
        if (sessionsThisRun == 0 && isEligible(fg)) {
            sessionsThisRun++
            recorder = SessionRecorder(fg, labelOf(fg), now, System.currentTimeMillis())
            loadMethod.reset()
            gameUid = runCatching { app.packageManager.getApplicationInfo(fg, 0).uid.toLong() }.getOrNull()
            DiagLog.i("engine", "Bắt đầu phiên: $fg")
        }
    }

    private fun readRenderSize(rec: SessionRecorder, now: Long) {
        rec.lastRenderReadNs = now
        // the HWC table alone first; the whole dump only if this firmware has no --hwclayers
        val full = rec.renderFullDump
        val cmd = PrivilegedShell.hwcLayers(rec.pkg, full) ?: return
        val out = runCatching { app.adb.exec(cmd, 5000) }.getOrNull() ?: return
        val r = GameResolution.parse(out, rec.layer)
        if (r == null) {
            rec.renderReadFails++
            rec.renderFullDump = true
            DiagLog.i("engine", "Độ phân giải game: chưa đọc được (${if (full) "dump đầy đủ" else "--hwclayers"}): " + out.trim().take(160).replace('\n', ' '))
            return
        }
        rec.renderReadFails = 0
        if (rec.renderSize == null || rec.renderSize!!.text != r.text)
            DiagLog.i("engine", "Độ phân giải game: ${r.text}" + (r.shownW?.let { " trên vùng ${it}×${r.shownH}" } ?: ""))
        rec.renderSize = r
        rec.renderSizes[r.text] = (rec.renderSizes[r.text] ?: 0) + 1
    }

    private fun resolveLayer(rec: SessionRecorder, now: Long) {
        rec.lastResolveNs = now
        // Detailed log only for the first attempts of a session (the log is shown to the user).
        val verbose = rec.resolveAttempts++ < 3
        val list = runCatching { app.adb.exec(PrivilegedShell.SF_LIST, 5000) }
            .onFailure { if (verbose) DiagLog.e("layer", "--list lỗi", it) }.getOrNull() ?: return
        val cands = LayerResolver.candidates(list, rec.pkg).take(4)
        if (cands.isEmpty()) {
            rec.layer = null
            if (verbose) {
                val lines = list.lines().filter { it.isNotBlank() }
                DiagLog.i("layer", "Không có layer chứa ${rec.pkg} (${lines.size} dòng). Mẫu: " +
                    lines.filter { it.contains("SurfaceView") }.take(2).joinToString(" | ") { it.trim().take(140) })
            }
            return
        }
        var best: String? = null; var bestFrames = -1
        for (c in cands) {
            val cmd = PrivilegedShell.sfLatency(c) ?: continue
            val raw = runCatching { app.adb.exec(cmd, 4000) }.getOrDefault("")
            val lat = SfLatency.parse(raw)
            if (verbose) DiagLog.i("layer", "Thử '${c.take(140)}': ${lat.slots} dòng, ${lat.rows} có dữ liệu" +
                if (lat.slots == 0) " · trả về: ${raw.trim().take(60).replace('\n', ' ')}" else "")
            if (lat.layerMissing) continue
            val recent = lat.presentNs.count { it > now - 1_000_000_000L }
            if (recent > bestFrames) { best = c; bestFrames = recent }
        }
        if (best == null && verbose && rec.resolveAttempts == 3)
            DiagLog.i("layer", "Không layer nào trả timestamp; dùng bộ đếm khung hợp thành (ước tính) nếu có")
        if (best != null && best != rec.layer) {
            val changed = rec.layer != null
            rec.layer = best
            rec.layersUsed += best
            DiagLog.i("engine", "Layer ${if (changed) "đổi sang" else "chọn"}: $best ($bestFrames khung/1s)")
            if (changed) rec.frames.ingest(SfLatency(null, LongArray(0), 0, 0, 1), now, true)
        }
    }

    private fun endSession(reason: String) {
        val rec = recorder ?: return
        recorder = null
        rec.finalizeSeconds(System.nanoTime(), flush = true)
        rec.trimPausedTail()
        rec.trimTail(app.prefs.trimEndSeconds)
        rec.trimHead(app.prefs.trimStartSeconds)
        val measured = rec.seconds.count { it.fps != null }
        DiagLog.i("engine", "Kết thúc phiên ${rec.pkg} ($reason): ${rec.seconds.size}s, $measured s có FPS")
        // Saved even without FPS (CPU, temperature and power are still useful); the report says
        // which seconds lack frame data.
        val min = app.prefs.minSessionSeconds
        if (rec.seconds.size >= min) {
            val cal = appSide.battery.calibration()
            app.io.execute { runCatching { app.store.save(rec, cal) }.onFailure { DiagLog.e("store", "Lưu phiên lỗi", it) } }
            note = "Đã lưu ${rec.label} · ${Fmt.clock(rec.seconds.size.toLong())}" +
                if (reason.startsWith("rời")) " (rời game)" else ""
        } else note = "${rec.seconds.size} s, ngắn hơn $min s: không lưu"
    }

    /** 1% Low of the session so far for the overlay, from per-second FPS like the report (cheap: one value per second). */
    private fun sessionLow1(rec: SessionRecorder?): Double? =
        rec?.seconds?.mapNotNull { it.fps }?.takeIf { it.size >= 10 }?.let { FpsStatistics.lowPerSecond(it) }

    private fun publish() {
        val rec = recorder
        val acc = rec?.frames
        val exact = if (rec?.pausedSinceNs == null) acc?.currentFps() else null
        val flipFps = if (exact == null && rec != null && rec.pausedSinceNs == null) rec.flips.currentFps() else null
        val fps = exact ?: flipFps
        val recent = acc?.recentFrameTimes(1200) ?: FloatArray(0)
        val low1 = sessionLow1(rec)
        val status = when {
            !running -> "Đã dừng"
            !app.adb.connected -> "Chưa kết nối gỡ lỗi không dây"
            rec == null -> "Mở game để bắt đầu đo"
            rec.pausedSinceNs != null -> "Tạm dừng: ${rec.label} ở nền"
            fps == null && rec.layer == null -> "Đang tìm layer khung hình…"
            fps == null -> "Đang chờ dữ liệu khung hình…"
            exact == null -> "SurfaceFlinger · bộ đếm khung hợp thành (ước tính)"
            else -> "SurfaceFlinger · present timestamp"
        }
        val snap = LiveSnapshot(running, app.adb.connected, rec?.pkg ?: fgPkg, rec?.label, rec != null, rec?.durationS ?: 0,
            fps, if (exact != null) acc?.currentFrameTimeMs() else flipFps?.takeIf { it > 0 }?.let { 1000.0 / it }, low1, status, lastSys,
            rec?.seconds?.takeLast(90)?.map { it.fps } ?: emptyList(), recent.takeLast(120).toFloatArray(), rec?.layer,
            rec?.renderSize, if (running) null else note, rec?.let { SmoothTarget.of(it.seconds) })
        latest = snap
        val ls = synchronized(listeners) { listeners.toList() }
        main.post { ls.forEach { it(snap) } }
    }
}
