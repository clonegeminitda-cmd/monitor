package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.SecondSample
import kotlin.math.abs

/** Who held the frame rate down: the game itself (map, menu, end screen) or the phone because of heat. */
enum class LockKind { GAME, THERMAL }

/** Seconds [startS, endS) during which the frame rate sat evenly on a lower cap. */
data class LockSegment(val startS: Int, val endS: Int, val capFps: Int, val kind: LockKind = LockKind.GAME, val tempC: Double? = null) {
    val seconds get() = endS - startS
}

/** Thresholds for [LockDetector] (unit-tested). */
data class LockConfig(
    val caps: IntArray = intArrayOf(20, 24, 25, 30, 40, 45, 48, 50, 60, 72, 90),
    /** Per-second FPS must stay within this many FPS of the cap. */
    val fpsTolerance: Double = 1.5,
    /** Share of the second's frames whose frame time is within [ftTolerance] of 1000 / cap. */
    val evenShare: Double = 0.75,
    val ftTolerance: Double = 0.2,
    /** The cap must be at most this fraction of the session's main level (P80 of per-second FPS). */
    val belowMain: Double = 0.8,
    val minSeconds: Int = 3,
    val minSessionSeconds: Int = 10,
    /** A neighbouring second below this fraction of the main level is the ramp into or out of the cap. */
    val rampBelow: Double = 0.9,
    /** Android thermal status (PowerManager) at or above this in at least half of a stretch: the phone capped it. */
    val thermalStatus: Int = 2,
    /** Battery temperature at or above this, together with a lowered CPU ceiling, marks a heat cap. */
    val hotBatteryC: Double = 43.0,
    /** Battery temperature at or above this alone marks a heat cap. */
    val veryHotBatteryC: Double = 46.0,
    /** Prime-cluster ceiling at most this share of the session's highest ceiling counts as lowered. */
    val capLowered: Double = 0.9,
    /** Seconds before a stretch that also count for its temperature (the heat that caused it). */
    val heatLeadS: Int = 5,
)

/**
 * Finds stretches where the frame rate was capped below what the session otherwise ran at, and
 * tells the game's own cap from the phone's heat cap ([classify]). The game itself caps the frame rate below what the session otherwise
 * ran at: Genshin Impact / Wuthering Waves drop to 30 FPS on the map, MOBA games to 60 on the
 * victory screen. Such a second has
 *  - per-second FPS within ±[LockConfig.fpsTolerance] of a common cap,
 *  - evenly paced frames at 1000 / cap ms (a genuine slowdown is uneven), and
 *  - a cap well below the session's main level.
 * At least [LockConfig.minSeconds] such seconds in a row at the same cap form a segment; one
 * ramp second on each side is added when it is clearly below the main level. Seconds with only
 * the estimated flip counter (no frame times) are never flagged, because evenness cannot be
 * checked.
 */
object LockDetector {
    fun detect(frames: FrameSeries, seconds: List<SecondSample>, cfg: LockConfig = LockConfig()): List<LockSegment> {
        val exact = seconds.filter { it.fps != null && it.flags and SecondSample.FLAG_FPS_ESTIMATED == 0 }
        if (exact.size < cfg.minSessionSeconds) return emptyList()
        val sorted = exact.map { it.fps!!.toFloat() }.toFloatArray().also { it.sort() }
        val main = Percentile.ofSorted(sorted, 80.0) ?: return emptyList()

        val span = (seconds.maxOf { it.t } + 1).coerceAtLeast(0)
        val perSec = arrayOfNulls<ArrayList<Float>>(span)
        for (i in 0 until frames.size) {
            val s = frames.endMs[i] / 1000
            if (s in 0 until span) (perSec[s] ?: ArrayList<Float>().also { perSec[s] = it }) += frames.frameTimeMs[i]
        }
        val byT = HashMap<Int, SecondSample>(seconds.size * 2).apply { for (s in seconds) put(s.t, s) }

        fun capOf(s: SecondSample): Int? {
            val f = s.fps ?: return null
            if (s.flags and SecondSample.FLAG_FPS_ESTIMATED != 0) return null
            val cap = cfg.caps.filter { abs(f - it) <= cfg.fpsTolerance }.minByOrNull { abs(f - it) } ?: return null
            if (cap > cfg.belowMain * main) return null
            val ft = perSec.getOrNull(s.t) ?: return null
            if (ft.size < cap / 2) return null
            val ideal = 1000.0 / cap
            val even = ft.count { abs(it - ideal) <= cfg.ftTolerance * ideal }
            return if (even >= cfg.evenShare * ft.size) cap else null
        }

        val out = ArrayList<LockSegment>()
        var runStart = -1; var runCap = 0; var prevT = Int.MIN_VALUE
        fun close() {
            if (runStart >= 0 && prevT + 1 - runStart >= cfg.minSeconds) out += LockSegment(runStart, prevT + 1, runCap)
            runStart = -1
        }
        for (s in seconds.sortedBy { it.t }) {
            val cap = capOf(s)
            if (cap != null && runStart >= 0 && cap == runCap && s.t == prevT + 1) { prevT = s.t; continue }
            close()
            if (cap != null) { runStart = s.t; runCap = cap; prevT = s.t }
        }
        close()

        fun ramp(t: Int): Boolean { val f = byT[t]?.fps; return f != null && f < cfg.rampBelow * main }
        val sessionCaps = seconds.mapNotNull { it.capPrimeMhz }
        val topCap = sessionCaps.maxOrNull()
        val capMoved = topCap != null && topCap - sessionCaps.min() >= 1.0
        return out.mapIndexed { k, g ->
            val lo = out.getOrNull(k - 1)?.endS ?: Int.MIN_VALUE
            val hi = out.getOrNull(k + 1)?.startS ?: Int.MAX_VALUE
            val start = if (g.startS - 1 >= lo && g.startS - 1 >= 0 && ramp(g.startS - 1)) g.startS - 1 else g.startS
            val end = if (g.endS + 1 <= hi && ramp(g.endS)) g.endS + 1 else g.endS
            classify(g.copy(startS = start, endS = end), seconds, topCap.takeIf { capMoved }, cfg)
        }
    }

    /**
     * A cap is the phone's (heat) rather than the game's when, during the stretch, Android reports
     * thermal status >= [LockConfig.thermalStatus] most of the time, or the battery is very hot, or
     * it is hot while the CPU ceiling has been lowered below the session's highest ceiling. A game
     * cap (map, menu) usually comes with none of these. Without temperature data it stays GAME.
     */
    internal fun classify(g: LockSegment, seconds: List<SecondSample>, topCap: Double?, cfg: LockConfig): LockSegment {
        val inside = seconds.filter { it.t >= g.startS && it.t < g.endS }
        val around = seconds.filter { it.t >= g.startS - cfg.heatLeadS && it.t < g.endS }
        val temp = around.mapNotNull { it.tempBattery }.maxOrNull()
        val statusHot = inside.count { (it.thermalStatus ?: 0) >= cfg.thermalStatus } * 2 >= inside.size && inside.isNotEmpty()
        val capLow = topCap != null && inside.mapNotNull { it.capPrimeMhz }.minOrNull()?.let { it <= cfg.capLowered * topCap } == true
        // 1.0.33 (root): the GPU driver's thermal ceiling is set by the thermal framework itself
        val gpuTop = seconds.mapNotNull { it.gpuCapMhz }.maxOrNull()
        val gpuThrottled = gpuTop != null && inside.isNotEmpty() &&
            inside.count { s -> s.gpuCapMhz?.let { it <= cfg.capLowered * gpuTop } == true } * 2 >= inside.size
        val heat = statusHot || gpuThrottled || (temp != null && (temp >= cfg.veryHotBatteryC || (temp >= cfg.hotBatteryC && capLow)))
        return g.copy(kind = if (heat) LockKind.THERMAL else LockKind.GAME, tempC = temp)
    }
}

/**
 * The part of a session that counts toward FPS statistics: frames and seconds inside excluded
 * segments are dropped. [seconds] has them removed (per-second FPS stats); [timeline] keeps
 * every second but without FPS in excluded ones, so time-ordered analysis does not join the two
 * sides of a gap.
 */
class FpsScope(val frames: FrameSeries, val seconds: List<SecondSample>, val timeline: List<SecondSample>, val excluded: List<LockSegment>) {
    val excludedSeconds get() = excluded.sumOf { it.seconds }

    companion object {
        /**
         * Stretches left out of the "without game cap" numbers: game caps by default, heat caps only
         * when the user flipped them (a heat cap is the phone's real performance, so it counts).
         * [flipped] holds start seconds whose default the user reversed in the report.
         */
        fun excludedOf(locks: List<LockSegment>, flipped: Set<Int>) = locks.filter { (it.kind == LockKind.GAME) != (it.startS in flipped) }

        fun of(frames: FrameSeries, seconds: List<SecondSample>, excluded: List<LockSegment>): FpsScope {
            if (excluded.isEmpty()) return FpsScope(frames, seconds, seconds, excluded)
            fun out(t: Int) = excluded.any { t >= it.startS && t < it.endS }
            val keep = (0 until frames.size).filter { !out(frames.endMs[it] / 1000) }
            val f = FrameSeries(FloatArray(keep.size) { frames.frameTimeMs[keep[it]] }, IntArray(keep.size) { frames.endMs[keep[it]] })
            val timeline = seconds.map { if (out(it.t)) it.copy(fps = null, frameTimeAvgMs = null) else it }
            return FpsScope(f, seconds.filter { !out(it.t) }, timeline, excluded)
        }
    }
}
