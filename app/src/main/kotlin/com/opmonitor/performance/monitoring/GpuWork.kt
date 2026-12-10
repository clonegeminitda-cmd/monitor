package com.opmonitor.performance.monitoring

/**
 * `dumpsys gpu --gpuwork` (GpuService; the shell uid may dump it): cumulative GPU active time per
 * (gpu_id, uid). GpuService collects it with an eBPF program on the `power/gpu_work_period`
 * kernel tracepoint, which GPU drivers must emit on devices launched with Android 14 or later.
 * This works where SELinux denies the shell every kgsl sysfs node (OnePlus 13, OxygenOS 16).
 *
 * ```
 * GPU work information.
 * gpu_id uid total_active_duration_ns total_inactive_duration_ns
 * 0 1000 1234 123
 * [errors:3]0 10123 4567 456
 * ```
 * Any other first line ("GPU work information is not available.", "Permission Denial…") means
 * the source is unavailable and is kept as the reason.
 */
class GpuWorkDump(val activeNs: Map<Long, Long>, val unavailable: String?) {
    companion object {
        private const val HEADER = "GPU work information."
        private val row = Regex("^(?:\\[errors:\\d+])?(\\d+) (\\d+) (\\d+) (\\d+)$")

        fun key(gpuId: Long, uid: Long) = (gpuId shl 32) or uid

        fun parse(text: String): GpuWorkDump {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.none { it == HEADER }) return GpuWorkDump(emptyMap(), lines.firstOrNull()?.take(120) ?: "Không có dữ liệu")
            val m = HashMap<Long, Long>()
            for (l in lines) {
                val g = row.matchEntire(l) ?: continue
                val gpu = g.groupValues[1].toLongOrNull() ?: continue
                val uid = g.groupValues[2].toLongOrNull() ?: continue
                val active = g.groupValues[3].toLongOrNull() ?: continue
                m[key(gpu, uid)] = active
            }
            return GpuWorkDump(m, null)
        }
    }
}

/**
 * GPU % from successive [GpuWorkDump]s: the sum over all UIDs of Δ active time / Δ wall time.
 *
 * - The driver reports a period (at most 1 s long) up to 2 s after it ended, so the value is
 *   averaged over a sliding window of about [windowNs] and trails the game by about a second.
 * - Work of different UIDs may overlap in time, so the sum is capped at 100 %.
 * - statsd clears the map now and then. A counter that goes backwards or disappears restarts
 *   the baseline instead of producing a value; so does a gap longer than [maxGapNs].
 *
 * This is GPU active time, not a frequency-derived load: nothing here looks at GPU clocks.
 */
class GpuWorkTracker(private val windowNs: Long = 3_000_000_000L, private val maxGapNs: Long = 6_000_000_000L) {
    private var prev: Map<Long, Long>? = null
    private var prevNs = 0L
    /** [end time, interval length, active time in the interval], oldest first. */
    private val window = ArrayDeque<LongArray>()
    var resets = 0; private set
    /** UID whose own share is reported in [focusPct] (the game), or null. */
    var focusUid: Long? = null
        set(v) { if (v != field) { field = v; focusPct = null } }
    /** GPU % of [focusUid] alone over the same window (no overlap with other apps can inflate it). */
    var focusPct: Double? = null; private set

    fun reset() { prev = null; window.clear(); focusPct = null }

    fun update(d: GpuWorkDump, tNs: Long): Double? {
        if (d.unavailable != null) { reset(); return null }
        val cur = d.activeNs
        val p = prev
        val dt = tNs - prevNs
        prev = cur; prevNs = tNs
        if (p == null) return null
        if (dt <= 0 || dt > maxGapNs) { window.clear(); return null }
        var active = 0L; var focus = 0L
        val fu = focusUid
        for ((k, v) in cur) {
            val before = p[k] ?: 0L
            if (v < before) { restart(); return null }
            active += v - before
            if (fu != null && (k and 0xFFFFFFFFL) == fu) focus += v - before
        }
        if (p.keys.any { it !in cur }) { restart(); return null }
        window.addLast(longArrayOf(tNs, dt, active, focus))
        while (window.size > 1 && tNs - window.first()[0] >= windowNs) window.removeFirst()
        var span = 0L; var busy = 0L; var mine = 0L
        for (w in window) { span += w[1]; busy += w[2]; mine += w[3] }
        if (span < 900_000_000L) return null
        focusPct = if (fu != null) (mine * 100.0 / span).coerceIn(0.0, 100.0) else null
        return (busy * 100.0 / span).coerceIn(0.0, 100.0)
    }

    private fun restart() { resets++; window.clear(); focusPct = null }
}
