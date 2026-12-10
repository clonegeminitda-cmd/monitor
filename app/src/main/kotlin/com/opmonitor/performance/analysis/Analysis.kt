package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.EnergySummary
import com.opmonitor.performance.model.FpsSummary
import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.Severity
import com.opmonitor.performance.model.Stat
import com.opmonitor.performance.model.StutterEvent
import com.opmonitor.performance.model.StutterKind
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

object Percentile {
    /**
     * Linear-interpolated percentile (Hyndman & Fan type 7, same as numpy's default) of an
     * ascending-sorted array. [p] in 0..100.
     */
    fun ofSorted(sorted: FloatArray, p: Double): Double? {
        if (sorted.isEmpty()) return null
        if (sorted.size == 1) return sorted[0].toDouble()
        val h = (sorted.size - 1) * p / 100.0
        val lo = floor(h).toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (h - lo) * (sorted[hi] - sorted[lo])
    }

    /**
     * Mean of the slowest [sharePct] % of an ascending-sorted array of frame times (at least one
     * frame). Shown in the report as "TB 1% khung chậm nhất", not as 1% Low: a handful of long
     * frames (camera cuts in a cutscene, loading) dominate it. 1.0.9 used it as 1% Low and a
     * steady 30 FPS cutscene read 16 (user report).
     */
    fun slowestMean(sorted: FloatArray, sharePct: Double): Double? {
        if (sorted.isEmpty()) return null
        val k = maxOf(1, ceil(sorted.size * sharePct / 100.0).toInt()).coerceAtMost(sorted.size)
        var sum = 0.0
        for (i in sorted.size - k until sorted.size) sum += sorted[i]
        return sum / k
    }
}

/** Frame intervals of one session, in present order. */
class FrameSeries(val frameTimeMs: FloatArray, val endMs: IntArray) {
    init { require(frameTimeMs.size == endMs.size) }
    val size get() = frameTimeMs.size

    companion object {
        /**
         * Builds frame intervals from present timestamps (ns). A new chain starts at every
         * [breaks] index (source lost, layer changed, possible buffer overflow) so no interval is
         * ever fabricated across a gap. Intervals longer than [pauseMs] mean the game presented
         * nothing new (paused / static screen) and are not counted as frame times.
         */
        fun fromPresentTimes(presentNs: LongArray, startNs: Long, breaks: Set<Int> = emptySet(), pauseMs: Double = 1000.0): FrameSeries {
            val ft = ArrayList<Float>(presentNs.size)
            val end = ArrayList<Int>(presentNs.size)
            for (i in 1 until presentNs.size) {
                if (i in breaks) continue
                val d = (presentNs[i] - presentNs[i - 1]) / 1_000_000.0
                if (d <= 0.0 || d > pauseMs) continue
                ft += d.toFloat(); end += ((presentNs[i] - startNs) / 1_000_000L).toInt()
            }
            return FrameSeries(ft.toFloatArray(), end.toIntArray())
        }
    }
}

/**
 * 1.0.28: the smoothness target of a session comes from the session itself. Of the first minute's
 * measured seconds, the faster half is taken and its average FPS (rounded) is the target: that is
 * what the game delivers when nothing gets in the way, so "smooth" means "as fast as its own good
 * moments". Fewer than [MIN_SECONDS] measured seconds: no target yet (callers fall back to 60).
 */
object SmoothTarget {
    const val WINDOW_S = 60
    const val MIN_SECONDS = 5
    const val FALLBACK = 60

    fun of(seconds: List<SecondSample>): Int? = ofFps(seconds.take(WINDOW_S).mapNotNull { it.fps })

    /** Common game frame-rate settings; the target is snapped to the nearest (1.0.31, the user's list). */
    val STEPS = intArrayOf(30, 45, 60, 90, 120, 144, 165, 185)

    fun ofFps(firstMinute: List<Double>): Int? {
        val v = firstMinute.filter { it > 0 }.sortedDescending()
        if (v.size < MIN_SECONDS) return null
        val top = v.take((v.size + 1) / 2)
        return snap(top.average())
    }

    /**
     * Nearest of [STEPS]. A tie goes to the higher step: the faster half of the seconds still
     * averages a little below the game's real cap, so the cap is more likely the higher one.
     */
    fun snap(fps: Double): Int = STEPS.minWith(compareBy<Int> { Math.abs(it - fps) }.thenByDescending { it })

    /** The target of a session (stored values from 1.0.28–1.0.30 were not snapped, so snap again). */
    fun forSession(extra: org.json.JSONObject, seconds: List<SecondSample>): Int =
        extra.optInt("smoothTarget", 0).takeIf { it > 0 }?.let { snap(it.toDouble()) } ?: of(seconds) ?: FALLBACK
}

object FpsStatistics {
    /** Minimum interval counts before a percentile is reported (otherwise "chưa đủ dữ liệu"). */
    const val MIN_FOR_P95 = 20
    const val MIN_FOR_P99 = 100
    const val MIN_FOR_P999 = 1000
    /** Vsync timestamp jitter tolerated when testing a frame against the smoothness target. */
    const val SMOOTH_TOLERANCE_MS = 0.5

    fun summarize(frames: FrameSeries, seconds: List<SecondSample>, targetFps: Int): FpsSummary {
        val ft = frames.frameTimeMs
        val n = ft.size
        val sorted = ft.copyOf().also { it.sort() }
        var sum = 0.0
        for (x in ft) sum += x
        val perSecond = seconds.mapNotNull { it.fps }
        val estimated = seconds.count { it.fps != null && it.flags and SecondSample.FLAG_FPS_ESTIMATED != 0 }
        // Per-frame timestamps give the exact time-weighted average. When some seconds only have
        // the composited-frame counter, every measured second is weighted equally instead (1 s each).
        val avg = if (estimated == 0 && n >= 2 && sum > 0) n * 1000.0 / sum
            else if (perSecond.isNotEmpty()) perSecond.average() else null

        val measured = perSecond.size
        val missing = seconds.size - measured
        val maxFps = perSecond.maxOrNull()
        val minFps = perSecond.minOrNull()
        var variance: Double? = null
        if (measured >= 2) {
            val mean = perSecond.average()
            variance = perSecond.sumOf { (it - mean) * (it - mean) } / measured
        }

        val p50 = if (n >= 2) Percentile.ofSorted(sorted, 50.0) else null
        val p95 = if (n >= MIN_FOR_P95) Percentile.ofSorted(sorted, 95.0) else null
        val p99 = if (n >= MIN_FOR_P99) Percentile.ofSorted(sorted, 99.0) else null
        val p999 = if (n >= MIN_FOR_P999) Percentile.ofSorted(sorted, 99.9) else null

        val targetFt = 1000.0 / targetFps + SMOOTH_TOLERANCE_MS
        val smooth = if (n >= 2) ft.count { it <= targetFt } * 100.0 / n else null
        val secAbove = if (measured > 0) perSecond.count { it >= targetFps - 0.5 } * 100.0 / measured else null

        return FpsSummary(
            frames = n, avgFps = avg, maxFps = maxFps, minFps = minFps,
            varianceFps2 = variance, stdDevFps = variance?.let { sqrt(it) },
            low1 = lowPerSecond(perSecond)?.let { if (avg != null) minOf(it, avg) else it },
            low1Frame = lowFps(sorted, 1.0, MIN_FOR_P99, avg), low5 = lowFps(sorted, 5.0, MIN_FOR_P95, avg), low01 = lowFps(sorted, 0.1, MIN_FOR_P999, avg),
            ftP50 = p50, ftP95 = p95, ftP99 = p99, ftP999 = p999,
            smoothnessPct = smooth, smoothTargetFps = targetFps, secondsAtOrAboveTargetPct = secAbove,
            pacingStabilityPct = pacingStability(ft), measuredSeconds = measured, missingSeconds = missing,
        )
    }

    /** Frames shown at least 1.5× as long as the median frame: share (%) and their mean frame time (ms). */
    data class SlowFrames(val sharePct: Double, val meanMs: Double, val medianMs: Double)

    fun slowFrames(ft: FloatArray): SlowFrames? {
        if (ft.size < MIN_FOR_P99) return null
        val sorted = ft.copyOf().also { it.sort() }
        val med = Percentile.ofSorted(sorted, 50.0) ?: return null
        var n = 0; var sum = 0.0
        for (x in ft) if (x >= 1.5 * med) { n++; sum += x }
        return SlowFrames(n * 100.0 / ft.size, if (n > 0) sum / n else 0.0, med)
    }

    /** 1% Low from per-second FPS (mean of the lowest 1 % of seconds, at least one), the way per-second tools show it. */
    fun lowPerSecond(perSecond: List<Double>, sharePct: Double = 1.0): Double? {
        if (perSecond.isEmpty()) return null
        val k = maxOf(1, ceil(perSecond.size * sharePct / 100.0).toInt())
        return perSecond.sorted().take(k).average()
    }

    /**
     * "x% Low" FPS = 1000 / the (100 − x)th percentile frame time, once there are [minFrames]:
     * the FPS that all but the slowest x % of frames reach. It is robust: rare long frames
     * (already listed as stutters) move it only once they exceed x % of the frames.
     *
     * It never shows above [avg]. When frames are very even and a few long hitches pull the
     * average down, 99 % of frames can be faster than the average pace, and 1000 / P99 alone
     * read 60,2 against AVG 59,9 (user report, 1.0.8). Then 1% Low is AVG: "at least 99 % of
     * frames were at or above the average".
     */
    fun lowFps(sorted: FloatArray, sharePct: Double, minFrames: Int, avg: Double? = null): Double? {
        if (sorted.size < minFrames) return null
        val p = Percentile.ofSorted(sorted, 100.0 - sharePct)?.takeIf { it > 0 } ?: return null
        val low = 1000.0 / p
        return if (avg != null) minOf(low, avg) else low
    }

    /**
     * Share of consecutive frame pairs whose frame time changes by at most
     * max(2 ms, 20 % of the previous frame time). 100 % = perfectly even pacing.
     */
    fun pacingStability(ft: FloatArray): Double? {
        if (ft.size < MIN_FOR_P95) return null
        var ok = 0
        for (i in 1 until ft.size) {
            val prev = ft[i - 1]
            if (abs(ft[i] - prev) <= maxOf(2.0f, 0.2f * prev)) ok++
        }
        return ok * 100.0 / (ft.size - 1)
    }
}

/** Thresholds for the stutter analyzer (configurable, unit-tested). */
data class StutterConfig(
    val window: Int = 31,
    val spikeRatio: Double = 2.0,
    val spikeMinExtraMs: Double = 8.0,
    val mediumRatio: Double = 3.0,
    val mediumMs: Double = 50.0,
    val severeRatio: Double = 5.0,
    val severeMs: Double = 100.0,
    val mergeMs: Long = 500,
    val lowFraction: Double = 0.75,
    val lowMinSeconds: Int = 3,
)

object StutterAnalyzer {
    fun analyze(frames: FrameSeries, seconds: List<SecondSample>, cfg: StutterConfig = StutterConfig()): List<StutterEvent> {
        val events = ArrayList<StutterEvent>()
        val ft = frames.frameTimeMs
        val ring = FloatArray(cfg.window)
        var filled = 0
        var last: StutterEvent? = null
        for (i in ft.indices) {
            if (filled >= 10) {
                val win = ring.copyOf(minOf(filled, cfg.window)); win.sort()
                val med = win[win.size / 2].toDouble()
                val x = ft[i].toDouble()
                if (x >= cfg.spikeRatio * med && x - med >= cfg.spikeMinExtraMs) {
                    val ratio = x / med
                    val sev = when {
                        ratio >= cfg.severeRatio || x >= cfg.severeMs -> Severity.SEVERE
                        ratio >= cfg.mediumRatio || x >= cfg.mediumMs -> Severity.MEDIUM
                        else -> Severity.LIGHT
                    }
                    val t = frames.endMs[i].toLong()
                    val ev = StutterEvent(t, StutterKind.SPIKE, sev, x, x.toLong(),
                        "Frame %.1f ms (trung vị gần đó %.1f ms)".format(x, med))
                    val prev = last
                    if (prev != null && prev.kind == StutterKind.SPIKE && t - prev.tMs <= cfg.mergeMs) {
                        if (x > (prev.frameTimeMs ?: 0.0)) { events[events.size - 1] = ev; last = ev }
                    } else { events += ev; last = ev }
                }
            }
            ring[i % cfg.window] = ft[i]
            if (filled < cfg.window) filled++
        }

        val fpsVals = seconds.mapNotNull { it.fps }.sorted()
        if (fpsVals.size >= 10) {
            val median = fpsVals[fpsVals.size / 2]
            if (median >= 20) {
                var runStart = -1
                var worst = Double.MAX_VALUE
                fun close(endIdx: Int) {
                    val len = endIdx - runStart
                    if (runStart >= 0 && len >= cfg.lowMinSeconds) {
                        val frac = worst / median
                        val sev = when { frac < 0.5 -> Severity.SEVERE; frac < 0.65 -> Severity.MEDIUM; else -> Severity.LIGHT }
                        events += StutterEvent(seconds[runStart].t * 1000L, StutterKind.SUSTAINED_LOW, sev, null, len * 1000L,
                            "FPS thấp nhất %.0f trong %d giây (trung vị phiên %.0f)".format(worst, len, median))
                    }
                    runStart = -1; worst = Double.MAX_VALUE
                }
                for (idx in seconds.indices) {
                    val f = seconds[idx].fps
                    if (f != null && f < cfg.lowFraction * median) {
                        if (runStart < 0) runStart = idx
                        worst = minOf(worst, f)
                    } else close(idx)
                }
                close(seconds.size)
            }
        }
        events.sortBy { it.tMs }
        return events
    }

    /**
     * Describes what other metrics did at the event time compared with the 10 s before it.
     * Only co-occurrence is reported; causation is never claimed.
     */
    fun correlate(ev: StutterEvent, seconds: List<SecondSample>): String {
        val sec = (ev.tMs / 1000).toInt()
        val at = seconds.firstOrNull { it.t == sec } ?: return "Không có mẫu hệ thống tại thời điểm này."
        val before = seconds.filter { it.t in (sec - 10) until sec }
        val notes = ArrayList<String>()
        fun cmp(name: String, unit: String, f: (SecondSample) -> Double?, delta: Double) {
            val now = f(at) ?: return
            val base = before.mapNotNull(f).takeIf { it.size >= 3 }?.average() ?: return
            if (now - base >= delta) notes += "$name tăng %.0f→%.0f%s".format(base, now, unit)
            else if (base - now >= delta) notes += "$name giảm %.0f→%.0f%s".format(base, now, unit)
        }
        cmp("CPU", "%", { it.cpuTotal }, 15.0)
        cmp("Nhân Prime", "%", { it.cpuPrime }, 20.0)
        cmp("GPU", "%", { it.gpu }, 15.0)
        cmp("Xung GPU", " MHz", { it.gpuMhz }, 100.0)
        cmp("Nhiệt CPU", "°C", { it.tempCpu }, 3.0)
        cmp("Nhiệt pin", "°C", { it.tempBattery }, 1.0)
        cmp("Công suất", " W", { it.powerW }, 1.5)
        val ts = at.thermalStatus
        if (ts != null && ts >= 2) notes += "Trạng thái nhiệt hệ thống: mức $ts"
        if (notes.isEmpty()) return "Không thấy thay đổi đáng kể của CPU/GPU/nhiệt/công suất cùng thời điểm."
        return notes.joinToString("; ") + ". Chỉ là trùng thời điểm, chưa đủ căn cứ kết luận nguyên nhân."
    }
}

object EnergyAnalyzer {
    /**
     * Trapezoidal integration of discharge power over time. Pairs of samples further apart than
     * [maxGapS] are not bridged (counted as gap), and charging seconds are excluded.
     * Averages are time-weighted.
     */
    fun summarize(seconds: List<SecondSample>, maxGapS: Double = 3.0): EnergySummary {
        var energyWs = 0.0; var covered = 0.0; var gap = 0.0; var charging = 0.0
        var prev: SecondSample? = null
        var maxP: Double? = null; var minP: Double? = null
        for (s in seconds) {
            if (s.charging == true) { charging += 1.0; prev = null; continue }
            val p = s.powerW
            if (p == null) { prev = null; continue }
            maxP = maxOf(maxP ?: p, p); minP = minOf(minP ?: p, p)
            val pr = prev
            if (pr != null) {
                val dt = (s.t - pr.t).toDouble()
                if (dt in 0.0..maxGapS && dt > 0) { energyWs += (pr.powerW!! + p) / 2.0 * dt; covered += dt }
                else gap += dt
            }
            prev = s
        }
        val drop = batteryDrop(seconds)
        val avg = if (covered > 0) energyWs / covered else null
        val wh = if (covered > 0) energyWs / 3600.0 else null
        return EnergySummary(avg, maxP, minP, wh, covered, gap, charging, drop, avg)
    }
}

/**
 * Battery level at the first measured second minus the last (Android reports whole percent, so a
 * short session reads 0–1 % even when it used a little). Negative when the phone gained charge.
 */
fun batteryDrop(seconds: List<SecondSample>): Double? {
    val batt = seconds.mapNotNull { it.batteryPct }
    return if (batt.size >= 2) batt.first() - batt.last() else null
}

/** "5%" used, "+3%" gained, or "—". */
fun batteryDropText(drop: Double?): String = when {
    drop == null -> "—"
    drop < 0 -> "+" + com.opmonitor.performance.core.Fmt.n(-drop, 0) + "%"
    else -> com.opmonitor.performance.core.Fmt.n(drop, 0) + "%"
}

object Stats {
    fun of(values: List<Double?>): Stat {
        val v = values.filterNotNull()
        if (v.isEmpty()) return Stat.NONE
        return Stat(v.minOrNull(), v.average(), v.maxOrNull())
    }
}
