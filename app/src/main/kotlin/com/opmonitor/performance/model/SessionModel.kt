package com.opmonitor.performance.model

/**
 * One row per measured second of a session. Any metric may be null (not measured / not
 * available); null is never written as 0.
 *
 * [fps] is the number of frames the game layer presented in that second (frames counted by
 * SurfaceFlinger present timestamp), or null if the frame source was unavailable.
 */
data class SecondSample(
    val t: Int,                    // seconds since session start
    val fps: Double?,
    val frameTimeAvgMs: Double?,
    val cpuTotal: Double?,         // % of all online cores
    val cpuCores: DoubleArray?,    // % per core, NaN for offline cores
    val cpuPrime: Double?,         // average % of the highest-frequency cluster
    val cpuPerf: Double?,          // average % of the other cluster(s)
    val gpu: Double?,              // %
    val gpuMhz: Double?,
    val tempBattery: Double?,
    val tempCpu: Double?,
    val tempGpu: Double?,
    val tempSkin: Double?,
    val powerW: Double?,           // battery discharge power (positive = discharging)
    val ramUsedMb: Double?,
    val batteryPct: Double?,
    val charging: Boolean?,
    val thermalStatus: Int?,
    val flags: Int = 0,
    // --- culprit sources (1.0.7); null when the firmware denies them or for older sessions ---
    val freqPrimeMhz: Double? = null,  // average clock of the prime cluster over the sample
    val freqPerfMhz: Double? = null,   // average clock of the other cluster
    val capPrimeMhz: Double? = null,   // current clock ceiling of the prime cluster (scaling_max_freq)
    val threadPct: Double? = null,     // busiest thread of the game, % of one core
    val threadName: String? = null,
    val gameCpuPct: Double? = null,    // all threads of the game, % of all cores
    val psiCpuMs: Double? = null,      // ms per second some task waited for a CPU
    val psiMemMs: Double? = null,      // ms per second some task stalled on memory (reclaim, zram)
    val psiIoMs: Double? = null,       // ms per second some task waited for storage
    // --- GPU (1.0.8) ---
    val gpuLoadPct: Double? = null,    // GPU busy % × clock / max clock: share of the GPU's full capacity
    val gpuGamePct: Double? = null,    // GPU busy % of the game's own UID
    // --- CPU "% sức thực" (1.0.15): busy × clock / max clock, see monitoring/CpuLoad.kt ---
    val cpuLoadPct: Double? = null,    // whole chip, cores weighted by max clock
    val cpuLoadPrime: Double? = null,  // prime cluster
    val cpuLoadPerf: Double? = null,   // the other cluster(s)
    // --- 1.0.33 (root): the GPU clock ceiling the thermal framework set (kgsl thermal_pwrlevel), MHz ---
    val gpuCapMhz: Double? = null,
) {
    /** Busiest single core (%), from [cpuCores]. */
    val cpuMaxCore: Double? get() = cpuCores?.filter { !it.isNaN() }?.maxOrNull()

    companion object {
        const val FLAG_FPS_SOURCE_LOST = 1
        const val FLAG_LAYER_CHANGED = 2
        const val FLAG_FRAMES_MAYBE_DROPPED_FROM_BUFFER = 4
        const val FLAG_SCREEN_OFF = 8
        /** FPS from SurfaceFlinger's composited-frame counter (no per-frame timestamps). */
        const val FLAG_FPS_ESTIMATED = 16
    }
}

enum class StutterKind(val vi: String) {
    SPIKE("Khung hình bị trễ"),
    SUSTAINED_LOW("FPS thấp kéo dài"),
    PACING("Nhịp khung hình không đều"),
}

enum class Severity(val vi: String) { LIGHT("Nhẹ"), MEDIUM("Trung bình"), SEVERE("Nghiêm trọng") }

data class StutterEvent(
    val tMs: Long,               // ms since session start
    val kind: StutterKind,
    val severity: Severity,
    val frameTimeMs: Double?,
    val durationMs: Long,
    val note: String,
)

/** Result of FpsStatistics; null fields mean "not enough data" and are shown as such. */
data class FpsSummary(
    val frames: Int,
    val avgFps: Double?,
    val maxFps: Double?,
    val minFps: Double?,
    val varianceFps2: Double?,
    val stdDevFps: Double?,
    /** 1% Low from per-second FPS (user's choice, 1.0.12: the way Scene shows it). */
    val low1: Double?,
    /** 1% Low per frame: 1000 / P99 frame time, capped at AVG. */
    val low1Frame: Double? = null,
    val low5: Double?,
    val low01: Double?,
    val ftP50: Double?,
    val ftP95: Double?,
    val ftP99: Double?,
    val ftP999: Double?,
    val smoothnessPct: Double?,
    val smoothTargetFps: Int,
    val secondsAtOrAboveTargetPct: Double?,
    val pacingStabilityPct: Double?,
    val measuredSeconds: Int,
    val missingSeconds: Int,
)

data class EnergySummary(
    val avgPowerW: Double?,
    val maxPowerW: Double?,
    val minPowerW: Double?,
    val energyWh: Double?,
    val coveredSeconds: Double,
    val gapSeconds: Double,
    val chargingSeconds: Double,
    val batteryDropPct: Double?,
    val whPerHour: Double?,
)

data class Stat(val min: Double?, val avg: Double?, val max: Double?) {
    companion object { val NONE = Stat(null, null, null) }
}
