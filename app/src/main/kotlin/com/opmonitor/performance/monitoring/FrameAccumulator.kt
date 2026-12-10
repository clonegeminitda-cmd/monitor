package com.opmonitor.performance.monitoring

import com.opmonitor.performance.analysis.FrameSeries

/**
 * Accumulates present timestamps from repeated `--latency` polls of one session and tracks
 * which time ranges are known to be complete ("coverage").
 *
 * SurfaceFlinger only keeps a short history (FrameTracker: 127 frames; Android 16 FrameTimeline:
 * this layer's frames among the last 64 display frames), so two polls are known to be contiguous
 * only if the newer dump still contains the newest frame of the older one. Otherwise the frames
 * in between were lost: the frame chain is broken there and the affected seconds are reported as
 * missing instead of being estimated.
 */
class FrameAccumulator(val startNs: Long) {
    private var presents = LongArray(4096)
    var count = 0; private set
    private val breaks = HashSet<Int>()
    private var lastNs = Long.MIN_VALUE

    /** Completed coverage segments [start, end] plus the open one. */
    private val segments = ArrayList<LongArray>()
    private var segStart = Long.MIN_VALUE
    private var segEnd = Long.MIN_VALUE

    var overflowCount = 0; private set
    var lastLayerMissing = false; private set

    private companion object {
        const val FENCE_MARGIN_NS = 50_000_000L
        const val BUFFER_FULL_ROWS = 120
    }

    /** Ingests one successful poll taken at [pollNs] (CLOCK_MONOTONIC, same clock as the timestamps). */
    fun ingest(lat: SfLatency, pollNs: Long, layerChanged: Boolean) {
        lastLayerMissing = lat.layerMissing
        if (lat.layerMissing) { closeSegment(); return }
        val p = lat.presentNs
        if (layerChanged || segStart == Long.MIN_VALUE) {
            closeSegment()
            // The dump is a contiguous history window, so a fresh segment is complete from its
            // oldest frame on (never before the session start, nor before frames already kept,
            // whose newer duplicates are skipped below). An empty dump only vouches for "now".
            segStart = if (p.isEmpty()) pollNs else maxOf(p.first(), startNs, if (lastNs == Long.MIN_VALUE) Long.MIN_VALUE else lastNs)
            if (count > 0) breaks += count
        } else {
            // Nothing was lost iff the dump's oldest frame is not newer than the newest frame we
            // already have, or (FrameTracker only) the layer has fewer frames than the table holds.
            // FrameTimeline never shows how full its window is, so only the first test applies.
            val contiguous = lastNs == Long.MIN_VALUE || p.isEmpty() || p.first() <= lastNs ||
                (!lat.shortWindow && lat.rows < BUFFER_FULL_ROWS)
            if (!contiguous) {
                overflowCount++
                closeSegment()
                segStart = p.first() // frames since the oldest buffered one are complete
                if (count > 0) breaks += count
            }
        }
        for (t in p) {
            if (t <= lastNs) continue
            if (t < startNs) { lastNs = t; continue }
            if (count == presents.size) presents = presents.copyOf(count * 2)
            presents[count++] = t
            lastNs = t
        }
        if (lastNs == Long.MIN_VALUE && p.isNotEmpty()) lastNs = p.last()
        segEnd = maxOf(segEnd, pollNs - FENCE_MARGIN_NS)
    }

    /** A poll failed (ADB error / timeout): coverage stops growing until the next success. */
    fun pollFailed() { /* coverage simply does not advance; contiguity is re-checked on next ingest */ }

    private fun closeSegment() {
        if (segStart != Long.MIN_VALUE && segEnd > segStart) segments += longArrayOf(segStart, segEnd)
        segStart = Long.MIN_VALUE; segEnd = Long.MIN_VALUE
    }

    val coveredUntilNs: Long get() = segEnd

    fun isCovered(fromNs: Long, toNs: Long): Boolean {
        if (segStart != Long.MIN_VALUE && fromNs >= segStart && toNs <= segEnd) return true
        return segments.any { fromNs >= it[0] && toNs <= it[1] }
    }

    /** Frames presented in (fromNs, toNs]. */
    fun framesIn(fromNs: Long, toNs: Long): Int {
        var lo = lowerBound(fromNs + 1)
        var n = 0
        while (lo < count && presents[lo] <= toNs) { n++; lo++ }
        return n
    }

    /** Average frame time (ms) of intervals ending in (fromNs, toNs] that do not cross a break or pause. */
    fun avgFrameTimeIn(fromNs: Long, toNs: Long, pauseMs: Double = 1000.0): Double? {
        var i = lowerBound(fromNs + 1)
        var sum = 0.0; var n = 0
        while (i < count && presents[i] <= toNs) {
            if (i > 0 && i !in breaks) {
                val d = (presents[i] - presents[i - 1]) / 1e6
                if (d > 0 && d <= pauseMs) { sum += d; n++ }
            }
            i++
        }
        return if (n > 0) sum / n else null
    }

    /** Current FPS: frames in the last complete second of coverage, or null if not covered. */
    fun currentFps(): Double? {
        val end = segEnd
        if (segStart == Long.MIN_VALUE || end - 1_000_000_000L < segStart) return null
        return framesIn(end - 1_000_000_000L, end).toDouble()
    }

    fun currentFrameTimeMs(): Double? {
        val end = segEnd
        if (segStart == Long.MIN_VALUE || end - 1_000_000_000L < segStart) return null
        return avgFrameTimeIn(end - 1_000_000_000L, end)
    }

    /** Recent frame times (ms) for the overlay mini graph, newest last. */
    fun recentFrameTimes(n: Int): FloatArray {
        val out = ArrayList<Float>()
        var i = count - 1
        while (i > 0 && out.size < n) {
            if (i !in breaks) out += ((presents[i] - presents[i - 1]) / 1e6).toFloat()
            i--
        }
        out.reverse()
        return out.toFloatArray()
    }

    fun toFrameSeries(pauseMs: Double = 1000.0): FrameSeries = FrameSeries.fromPresentTimes(presents.copyOf(count), startNs, breaks, pauseMs)

    private fun lowerBound(t: Long): Int {
        var lo = 0; var hi = count
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (presents[mid] < t) lo = mid + 1 else hi = mid }
        return lo
    }
}
