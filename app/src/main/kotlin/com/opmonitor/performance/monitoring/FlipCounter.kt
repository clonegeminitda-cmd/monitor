package com.opmonitor.performance.monitoring

/**
 * Fallback FPS source: SurfaceFlinger's page-flip counter, sampled at every poll.
 *
 * It counts frames the display actually composited, which for a full-screen game is the game's
 * presented frame rate. Unlike `--latency` it gives no per-frame timestamps, so it cannot produce
 * frame-time percentiles (1% Low) and other on-screen updates (e.g. this app's overlay) can add a
 * frame or two per second. Seconds measured this way are flagged as estimated.
 */
class FlipCounter {
    private var t = LongArray(256)
    private var v = LongArray(256)
    private var n = 0
    private var lastRaw = -1L
    private var wraps = 0L

    val size get() = n

    /** [raw] is the counter value read at [tNs] (CLOCK_MONOTONIC). */
    fun add(tNs: Long, raw: Long) {
        if (n > 0 && tNs <= t[n - 1]) return
        val r = raw and 0xffffffffL
        if (lastRaw >= 0 && r < lastRaw) {
            // A small decrease means the counter was reset (display change); start a new run.
            if (lastRaw - r > 0x80000000L) wraps += 0x100000000L else { lastRaw = r; breakRun(tNs, r); return }
        }
        lastRaw = r
        append(tNs, r + wraps)
    }

    private fun breakRun(tNs: Long, r: Long) {
        // Insert a gap marker so no interval spans the reset.
        append(tNs - 1, Long.MIN_VALUE)
        wraps = 0
        append(tNs, r)
    }

    private fun append(tNs: Long, value: Long) {
        if (n == t.size) { t = t.copyOf(n * 2); v = v.copyOf(n * 2) }
        t[n] = tNs; v[n] = value; n++
    }

    /** Interpolated cumulative count at [ts], or null when [ts] is not between two close samples. */
    private fun valueAt(ts: Long, maxGapNs: Long): Double? {
        if (n < 2 || ts < t[0] || ts > t[n - 1]) return null
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (t[mid] <= ts) lo = mid else hi = mid }
        if (v[lo] == Long.MIN_VALUE || v[hi] == Long.MIN_VALUE) return null
        if (t[hi] - t[lo] > maxGapNs) return null
        if (t[hi] == t[lo]) return v[lo].toDouble()
        val f = (ts - t[lo]).toDouble() / (t[hi] - t[lo])
        return v[lo] + f * (v[hi] - v[lo])
    }

    /** Frames composited in [fromNs, toNs], or null if that window is not covered by samples. */
    fun framesIn(fromNs: Long, toNs: Long, maxGapNs: Long = 2_500_000_000L): Double? {
        val a = valueAt(fromNs, maxGapNs) ?: return null
        val b = valueAt(toNs, maxGapNs) ?: return null
        // Every sample inside the window must be a real value (no reset inside).
        var i = lowerBound(fromNs)
        while (i < n && t[i] <= toNs) { if (v[i] == Long.MIN_VALUE) return null; i++ }
        return (b - a).coerceAtLeast(0.0)
    }

    /** First index with t >= [ts]. */
    private fun lowerBound(ts: Long): Int {
        var lo = 0; var hi = n
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (t[mid] < ts) lo = mid + 1 else hi = mid }
        return lo
    }

    fun isCovered(fromNs: Long, toNs: Long) = framesIn(fromNs, toNs) != null

    /** FPS over the last second of samples. */
    fun currentFps(): Double? {
        if (n < 2) return null
        val end = t[n - 1]
        return framesIn(end - 1_000_000_000L, end)
    }
}
