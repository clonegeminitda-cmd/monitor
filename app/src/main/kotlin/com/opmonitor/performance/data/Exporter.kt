package com.opmonitor.performance.data

import com.opmonitor.performance.analysis.CulpritAnalyzer
import com.opmonitor.performance.analysis.EnergyAnalyzer
import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.analysis.Stats
import com.opmonitor.performance.analysis.StutterAnalyzer
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * CSV / JSON export. Values that were not measured are written as empty CSV cells / JSON null
 * together with a quality column — never as 0.
 */
object Exporter {
    const val SCHEMA_VERSION = 1
    /** Set by [com.opmonitor.performance.OpmApp] from the installed package. */
    @Volatile var appVersion = "?"

    private fun n(v: Double?, d: Int = 2) = if (v == null || v.isNaN()) "" else String.format(Locale.US, "%.${d}f", v)
    private fun j(v: Double?): Any = if (v == null || v.isNaN() || v.isInfinite()) JSONObject.NULL else v

    fun csv(s: SessionData): String {
        val sb = StringBuilder()
        sb.append("t_s,timestamp_ms,fps,frame_time_avg_ms,cpu_total_pct,cpu_prime_pct,cpu_perf_pct,gpu_pct,gpu_mhz,temp_battery_c,temp_cpu_c,temp_gpu_c,temp_skin_c,battery_power_w,ram_used_mb,battery_pct,charging,thermal_status,cpu_max_core_pct,freq_prime_mhz,freq_perf_mhz,cap_prime_mhz,top_thread_pct,top_thread,game_cpu_pct,psi_cpu_ms,psi_mem_ms,psi_io_ms,gpu_load_pct,gpu_game_pct,cpu_load_pct,cpu_load_prime_pct,cpu_load_perf_pct,gpu_cap_mhz,quality\n")
        for (x in s.seconds) {
            val q = ArrayList<String>()
            if (x.fps == null) q += "fps_missing"
            if (s.scope.excluded.any { x.t >= it.startS && x.t < it.endS }) q += "fps_lock_excluded"
            if (s.locks.any { it.kind == com.opmonitor.performance.analysis.LockKind.THERMAL && x.t >= it.startS && x.t < it.endS }) q += "fps_heat_capped"
            if (x.flags and com.opmonitor.performance.model.SecondSample.FLAG_FPS_ESTIMATED != 0) q += "fps_from_flip_counter"
            if (x.flags and com.opmonitor.performance.model.SecondSample.FLAG_SCREEN_OFF != 0) q += "screen_off"
            if (x.cpuTotal == null) q += "cpu_missing"
            if (x.gpu == null) q += "gpu_missing"
            if (x.powerW == null) q += "power_missing"
            sb.append(x.t).append(',').append(s.meta.startWall + x.t * 1000L).append(',')
                .append(n(x.fps, 1)).append(',').append(n(x.frameTimeAvgMs)).append(',').append(n(x.cpuTotal, 1)).append(',')
                .append(n(x.cpuPrime, 1)).append(',').append(n(x.cpuPerf, 1)).append(',').append(n(x.gpu, 1)).append(',')
                .append(n(x.gpuMhz, 0)).append(',').append(n(x.tempBattery, 1)).append(',').append(n(x.tempCpu, 1)).append(',')
                .append(n(x.tempGpu, 1)).append(',').append(n(x.tempSkin, 1)).append(',').append(n(x.powerW, 3)).append(',')
                .append(n(x.ramUsedMb, 0)).append(',').append(n(x.batteryPct, 0)).append(',')
                .append(x.charging?.let { if (it) "1" else "0" } ?: "").append(',').append(x.thermalStatus?.toString() ?: "").append(',')
                .append(n(x.cpuMaxCore, 1)).append(',').append(n(x.freqPrimeMhz, 0)).append(',').append(n(x.freqPerfMhz, 0)).append(',')
                .append(n(x.capPrimeMhz, 0)).append(',').append(n(x.threadPct, 1)).append(',').append(x.threadName?.replace(Regex("[,\"\\r\\n]"), "_") ?: "").append(',')
                .append(n(x.gameCpuPct, 1)).append(',').append(n(x.psiCpuMs, 1)).append(',').append(n(x.psiMemMs, 1)).append(',').append(n(x.psiIoMs, 1)).append(',')
                .append(n(x.gpuLoadPct, 1)).append(',').append(n(x.gpuGamePct, 1)).append(',')
                .append(n(x.cpuLoadPct, 1)).append(',').append(n(x.cpuLoadPrime, 1)).append(',').append(n(x.cpuLoadPerf, 1)).append(',')
                .append(n(x.gpuCapMhz, 0)).append(',')
                .append(if (q.isEmpty()) "ok" else q.joinToString("|")).append('\n')
        }
        return sb.toString()
    }

    fun gpuSource(src: String): String = when {
        src == "gpuwork" -> "dumpsys gpu --gpuwork: sum over UIDs of GPU active time / wall time (eBPF gpu_work_period), ~3 s sliding average, capped at 100%"
        src.isNotEmpty() -> "kgsl busy counter via adb shell ($src)"
        else -> "not available (kgsl denied by SELinux and no gpuwork data)"
    }

    fun json(s: SessionData, targetFps: Int): String {
        val fps = FpsStatistics.summarize(s.scope.frames, s.scope.seconds, targetFps)
        val whole = FpsStatistics.summarize(s.frames, s.seconds, targetFps)
        val en = EnergyAnalyzer.summarize(s.seconds)
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION).put("app", "OnePlus Performance Monitor $appVersion")
        root.put("session", JSONObject().put("id", s.meta.id).put("package", s.meta.pkg).put("appLabel", s.meta.appLabel)
            .put("title", s.meta.title ?: JSONObject.NULL).put("startWallMs", s.meta.startWall).put("endWallMs", s.meta.endWall)
            .put("durationS", s.meta.durationS).put("conditions", s.meta.extra))
        root.put("device", s.meta.device)
        root.put("sources", JSONObject()
            .put("fps", "dumpsys SurfaceFlinger --latency (present timestamps per frame) — FPS hiển thị, chưa xác minh FPS render gốc")
            .put("cpu", "/proc/stat jiffies delta via adb shell").put("gpu", gpuSource(s.meta.extra.optString("gpuSource")))
            .put("temperature", "battery: ACTION_BATTERY_CHANGED; cpu/gpu/skin: Thermal HAL via dumpsys thermalservice")
            .put("power", "BatteryManager CURRENT_NOW x EXTRA_VOLTAGE x dual-cell factor (battery discharge power, not SoC power)")
            .put("cpuClock", "cpufreq/policy*/stats/time_in_state delta (average per sample), scaling_max_freq for the ceiling")
            .put("threads", "/proc/<pid>/task/*/schedstat run time delta per thread of the game's main process (100% = one core)")
            .put("pressure", "/proc/pressure/{cpu,memory,io} 'some' total delta, ms of stall per second")
            .put("gpuClock", "sysfs clock node if readable, else a background perfetto trace (ftrace power/gpu_frequency, kgsl_gpu_frequency, devfreq polling 0.5 s), time-weighted over the gpuwork window")
            .put("gpuLoad", "gpu busy % x gpu clock / max gpu clock (max: " + s.meta.extra.optString("gpuMaxSource").ifEmpty { "unknown" } + "); " +
                "clock = busy-weighted over power/gpu_work_period events when the trace has them (conditions.gpuLoadMethod 'busy'), else time-weighted ('time')")
            .put("cpuLoad", "per core busy % x clock / cpuinfo_max_freq, cores weighted by max clock; clock = busy-weighted over ~250 ms steps in deep mode " +
                "(conditions.cpuLoadMethod 'dense'), else the time_in_state average of the sample ('coarse')")
            .put("lows", "low1 = mean of the lowest 1% of per-second FPS (at least one second), capped at avgFps; low1Frame/low5/low01 = min(1000 / P(100-x) frame time, avgFps)")
            .put("gameResolution", "conditions.gameRes: source crop of the game's SurfaceView in the SurfaceFlinger HWC layer table (render size, not the display size)")
            .put("gpuGame", "gpuwork active time of the game's own UID / wall time")
            .put("suspect", "highest-priority saturated source in the event second and the next one (samples ~1/s): a suspect, not proof"))
        root.put("statistics", JSONObject()
            .put("frames", fps.frames).put("avgFps", j(fps.avgFps)).put("maxFps", j(fps.maxFps)).put("minFps", j(fps.minFps))
            .put("varianceFps2", j(fps.varianceFps2)).put("stdDevFps", j(fps.stdDevFps))
            .put("varianceMethod", "population variance of per-second FPS series (frames presented per measured second)")
            .put("low1", j(fps.low1)).put("low1Frame", j(fps.low1Frame)).put("low5", j(fps.low5)).put("low01", j(fps.low01))
            .put("lowMethod", "FPS Low theo phân vị Frame Time: 1000 / P(99|95|99.9) of frame times, linear interpolation")
            .put("frameTimeP50", j(fps.ftP50)).put("frameTimeP95", j(fps.ftP95)).put("frameTimeP99", j(fps.ftP99)).put("frameTimeP999", j(fps.ftP999))
            .put("smoothnessPct", j(fps.smoothnessPct)).put("smoothTargetFps", fps.smoothTargetFps)
            .put("secondsAtOrAboveTargetPct", j(fps.secondsAtOrAboveTargetPct)).put("pacingStabilityPct", j(fps.pacingStabilityPct))
            .put("measuredSeconds", fps.measuredSeconds).put("missingSeconds", fps.missingSeconds)
            .put("avgPowerW", j(en.avgPowerW)).put("maxPowerW", j(en.maxPowerW)).put("minPowerW", j(en.minPowerW))
            .put("energyWh", j(en.energyWh)).put("energyEstimated", true).put("powerCoveredS", en.coveredSeconds)
            .put("powerGapS", en.gapSeconds).put("chargingS", en.chargingSeconds).put("batteryDropPct", j(en.batteryDropPct))
            .put("tempBattery", stat(Stats.of(s.seconds.map { it.tempBattery }))).put("tempCpu", stat(Stats.of(s.seconds.map { it.tempCpu })))
            .put("cpuTotal", stat(Stats.of(s.seconds.map { it.cpuTotal }))).put("gpu", stat(Stats.of(s.seconds.map { it.gpu }))))
        root.put("statisticsScope", if (s.scope.excluded.isEmpty()) "whole session"
            else "statistics and stutter events exclude the fpsLockSegments marked excluded (game caps; heat caps stay in); the app's report and list show statisticsWholeSession; temperature, CPU/GPU and power use the whole session")
        root.put("statisticsWholeSession", JSONObject()
            .put("avgFps", j(whole.avgFps)).put("maxFps", j(whole.maxFps)).put("minFps", j(whole.minFps))
            .put("low1", j(whole.low1)).put("low1Frame", j(whole.low1Frame)).put("low5", j(whole.low5)).put("low01", j(whole.low01))
            .put("smoothnessPct", j(whole.smoothnessPct)).put("measuredSeconds", whole.measuredSeconds))
        val locks = JSONArray()
        for (g in s.locks) locks.put(JSONObject().put("startS", g.startS).put("endS", g.endS).put("capFps", g.capFps)
            .put("cause", if (g.kind == com.opmonitor.performance.analysis.LockKind.THERMAL) "phone_heat" else "game")
            .put("batteryTempC", j(g.tempC)).put("excluded", g in s.scope.excluded))
        root.put("fpsLockSegments", locks)
        val clocks = s.meta.extra.optDouble("primeMaxMhz").takeIf { !it.isNaN() } to s.meta.extra.optDouble("perfMaxMhz").takeIf { !it.isNaN() }
        val ev = JSONArray()
        for (e in s.scopedEvents) ev.put(JSONObject().put("tMs", e.tMs).put("kind", e.kind.name).put("severity", e.severity.name)
            .put("frameTimeMs", j(e.frameTimeMs)).put("durationMs", e.durationMs).put("note", e.note)
            .put("correlation", StutterAnalyzer.correlate(e, s.seconds))
            .put("suspect", CulpritAnalyzer.classify(e, s.seconds, clocks.first, clocks.second).let { r ->
                JSONObject().put("main", r.main.name).put("all", JSONArray(r.all.map { it.name })).put("note", r.text) }))
        root.put("stutterEvents", ev)
        val samples = JSONArray()
        for (x in s.seconds) samples.put(JSONObject().put("t", x.t).put("fps", j(x.fps)).put("frameTimeMs", j(x.frameTimeAvgMs))
            .put("cpu", j(x.cpuTotal)).put("cpuPrime", j(x.cpuPrime)).put("cpuPerf", j(x.cpuPerf)).put("gpu", j(x.gpu)).put("gpuMhz", j(x.gpuMhz))
            .put("tempBattery", j(x.tempBattery)).put("tempCpu", j(x.tempCpu)).put("tempGpu", j(x.tempGpu)).put("tempSkin", j(x.tempSkin))
            .put("powerW", j(x.powerW)).put("ramMb", j(x.ramUsedMb)).put("batteryPct", j(x.batteryPct))
            .put("charging", x.charging ?: JSONObject.NULL).put("flags", x.flags)
            .put("cpuMaxCore", j(x.cpuMaxCore)).put("freqPrimeMhz", j(x.freqPrimeMhz)).put("freqPerfMhz", j(x.freqPerfMhz))
            .put("capPrimeMhz", j(x.capPrimeMhz)).put("topThreadPct", j(x.threadPct)).put("topThread", x.threadName ?: JSONObject.NULL)
            .put("gameCpuPct", j(x.gameCpuPct)).put("psiCpuMs", j(x.psiCpuMs)).put("psiMemMs", j(x.psiMemMs)).put("psiIoMs", j(x.psiIoMs))
            .put("gpuLoadPct", j(x.gpuLoadPct)).put("gpuGamePct", j(x.gpuGamePct))
            .put("cpuLoadPct", j(x.cpuLoadPct)).put("cpuLoadPrimePct", j(x.cpuLoadPrime)).put("cpuLoadPerfPct", j(x.cpuLoadPerf)))
        root.put("samples", samples)
        root.put("quality", JSONObject().put("missingFpsSeconds", fps.missingSeconds)
            .put("pollOk", s.meta.extra.optInt("pollOk")).put("pollFail", s.meta.extra.optInt("pollFail"))
            .put("bufferOverflows", s.meta.extra.optInt("overflows")).put("powerConfidence", s.meta.extra.optString("powerConfidence")))
        return root.toString(2)
    }

    private fun stat(st: com.opmonitor.performance.model.Stat) = JSONObject().put("min", j(st.min)).put("avg", j(st.avg)).put("max", j(st.max))
}
