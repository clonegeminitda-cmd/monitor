package com.opmonitor.performance.monitoring

/**
 * GPU clock without root. SELinux denies the shell every kgsl/devfreq sysfs node on OxygenOS 16,
 * but the shell may record a trace with `perfetto`, whose `traced_probes` daemon reads them:
 *  - ftrace `power/gpu_frequency` and `kgsl/kgsl_gpu_frequency`, emitted by the GPU driver on
 *    every clock change (state / gpu_freq in kHz);
 *  - `linux.sys_stats` devfreq polling (`/sys/class/devfreq/<gpu>/cur_freq`), which also gives
 *    the clock while it does not change.
 * The trace is written into a file every second ([com.opmonitor.performance.adb.PrivilegedShell.PERFETTO_START])
 * and read back incrementally; this file decodes the few protobuf fields needed.
 * Timestamps are CLOCK_BOOTTIME (perfetto's default), the same clock as
 * `SystemClock.elapsedRealtimeNanos()`.
 */
data class FreqPoint(val tNs: Long, val mhz: Double)

/**
 * One `power/gpu_work_period` event (1.0.17): during [startNs, endNs] (the driver's own clock, see
 * [GpuWorkPeriods]) the GPU ran work of [uid] for [activeNs] in total. [tsNs] is when the event was
 * emitted (CLOCK_BOOTTIME); drivers emit a period up to ~2 s after it ended. It is the same
 * tracepoint `dumpsys gpu --gpuwork` sums up, but with its time span, so busy time can be put
 * against the clock that was running at that moment.
 */
/** One `power/cpu_frequency` event (1.0.22, benchmark trace only): [cpu]'s cluster switched to [mhz]. */
data class CpuFreqPoint(val tNs: Long, val cpu: Int, val mhz: Double)

data class WorkPeriod(val tsNs: Long, val uid: Long, val startNs: Long, val endNs: Long, val activeNs: Long)

object PerfettoGpuFreq {
    // Trace.packet = 1; TracePacket.timestamp = 8, ftrace_events = 1, sys_stats = 7
    // FtraceEventBundle.event = 2; FtraceEvent.timestamp = 1, gpu_frequency = 332, kgsl_gpu_frequency = 509
    // GpuFrequencyFtraceEvent.state = 2 (kHz); KgslGpuFrequencyFtraceEvent.gpu_freq = 1 (kHz)
    // FtraceEvent.gpu_work_period = 488: gpu_id = 1, uid = 2, start_time_ns = 3, end_time_ns = 4, total_active_duration_ns = 5
    // SysStats.devfreq = 10; DevfreqValue.key = 1, value = 2

    /** Result of decoding bytes from a trace file: points found and how many bytes were whole packets. */
    class Chunk(val points: List<FreqPoint>, val consumed: Int, val devfreqKeys: Set<String>, val periods: List<WorkPeriod> = emptyList(),
                /** How many ftrace events of each kind were in the bytes (1.0.18, to see what the firmware lets through). */
                val events: Map<String, Int> = emptyMap(), val cpuPoints: List<CpuFreqPoint> = emptyList())

    /** Names of the FtraceEvent fields this decoder meets; others are counted as "#<field>". */
    private val EVENT_NAMES = mapOf(16 to "clock_set_rate", 332 to "gpu_frequency", 488 to "gpu_work_period", 509 to "kgsl_gpu_frequency",
        534 to "kgsl_adreno_cmdbatch_queued", 535 to "kgsl_adreno_cmdbatch_submitted", 536 to "kgsl_adreno_cmdbatch_sync", 537 to "kgsl_adreno_cmdbatch_retired")

    /** A Linux clock that drives the Adreno 3D core (power/clock_set_rate names are SoC-specific). */
    fun isGpuClock(name: String) = name.contains("gfx3d", true) || name.contains("gpu_cc_gx", true) || name.contains("kgsl", true)

    private class Reader(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) {
                if (p >= end) throw IndexOutOfBoundsException()
                val x = b[p++].toInt() and 0xFF
                r = r or ((x and 0x7F).toLong() shl s)
                if (x and 0x80 == 0) return r
                s += 7
                if (s > 63) throw IllegalStateException("varint")
            }
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> p += 8
                2 -> { val n = varint().toInt(); p += n }
                5 -> p += 4
                else -> throw IllegalStateException("wire $wire")
            }
            if (p > end) throw IndexOutOfBoundsException()
        }
        fun sub(): Reader { val n = varint().toInt(); if (n < 0 || p + n > end) throw IndexOutOfBoundsException(); val r = Reader(b, p, p + n); p += n; return r }
    }

    /** GPU devfreq entries are named after the kgsl device (e.g. "3d00000.qcom,kgsl-3d0") or contain "gpu". */
    fun isGpuDevfreq(key: String) = key.contains("kgsl", true) || key.contains("gpu", true) || key.contains("mali", true)

    /** devfreq reports Hz on most kernels; ftrace kHz. A GPU runs at 100–2000 MHz, so the unit is unambiguous. */
    fun toMhz(v: Long): Double? = when {
        v <= 0 -> null
        v >= 20_000_000L -> v / 1e6   // Hz
        v >= 20_000L -> v / 1e3       // kHz
        else -> v.toDouble()          // MHz
    }

    /** Decodes whole `packet` fields of a Trace from [from]; a trailing partial packet is left for the next read. */
    fun decode(bytes: ByteArray, from: Int = 0): Chunk {
        val out = ArrayList<FreqPoint>()
        val keys = HashSet<String>()
        val periods = ArrayList<WorkPeriod>()
        val counts = HashMap<String, Int>()
        val cpuPts = ArrayList<CpuFreqPoint>()
        var pos = from
        while (pos < bytes.size) {
            val r = Reader(bytes, pos, bytes.size)
            try {
                val tag = r.varint()
                val field = (tag ushr 3).toInt(); val wire = (tag and 7).toInt()
                if (field == 1 && wire == 2) packet(r.sub(), out, keys, periods, counts, cpuPts) else r.skip(wire)
            } catch (e: IndexOutOfBoundsException) {
                break // incomplete packet: wait for the next write
            } catch (e: IllegalStateException) {
                break // not a trace (or corrupted): stop here
            }
            pos = r.p
        }
        return Chunk(out, pos - from, keys, periods, counts, cpuPts)
    }

    private fun packet(r: Reader, out: MutableList<FreqPoint>, keys: MutableSet<String>, periods: MutableList<WorkPeriod>, counts: MutableMap<String, Int>, cpuPts: MutableList<CpuFreqPoint>) {
        var ts: Long? = null
        val devfreq = ArrayList<Long>()
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when {
                f == 8 && w == 0 -> ts = r.varint()
                f == 1 && w == 2 -> bundle(r.sub(), out, periods, counts, cpuPts)
                f == 7 && w == 2 -> sysStats(r.sub(), devfreq, keys)
                else -> r.skip(w)
            }
        }
        val t = ts ?: return
        // several GPU entries are unusual; the highest clock is the 3D core
        devfreq.mapNotNull { toMhz(it) }.maxOrNull()?.let { out += FreqPoint(t, it) }
    }

    private fun bundle(r: Reader, out: MutableList<FreqPoint>, periods: MutableList<WorkPeriod>, counts: MutableMap<String, Int>, cpuPts: MutableList<CpuFreqPoint>) {
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            if (f == 2 && w == 2) event(r.sub(), out, periods, counts, cpuPts) else r.skip(w)
        }
    }

    private fun event(r: Reader, out: MutableList<FreqPoint>, periods: MutableList<WorkPeriod>, counts: MutableMap<String, Int>, cpuPts: MutableList<CpuFreqPoint>) {
        var ts: Long? = null; var khz: Long? = null; var work: LongArray? = null; var cpuFreq: LongArray? = null
        fun count(name: String) { counts[name] = (counts[name] ?: 0) + 1 }
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when {
                f == 1 && w == 0 -> ts = r.varint()
                f == 332 && w == 2 -> { count("gpu_frequency"); khz = field(r.sub(), 2) ?: khz }
                f == 509 && w == 2 -> { count("kgsl_gpu_frequency"); khz = field(r.sub(), 1) ?: khz }
                f == 488 && w == 2 -> { count("gpu_work_period"); work = fields(r.sub(), 5) }
                f == 327 && w == 2 -> { val g = generic(r.sub()); count(g.first); khz = g.second ?: khz }
                f == 11 && w == 2 -> { count("cpu_frequency"); cpuFreq = fields(r.sub(), 2) } // state (kHz) = 1, cpu_id = 2
                f == 16 && w == 2 -> { val c = clockSetRate(r.sub()); count("clock_set_rate:" + c.first); khz = c.second ?: khz }
                w == 2 && f > 2 -> { count(EVENT_NAMES[f] ?: "#$f"); r.skip(w) }
                else -> r.skip(w)
            }
        }
        val t = ts ?: return
        work?.let { v -> if (v[3] > v[2]) periods += WorkPeriod(t, v[1], v[2], v[3], v[4]) }
        cpuFreq?.let { v -> if (v[0] > 0) cpuPts += CpuFreqPoint(t, v[1].toInt(), v[0] / 1000.0) }
        val k = khz ?: return
        toMhz(k)?.let { out += FreqPoint(t, it) }
    }

    /**
     * An event perfetto has no message for (GenericFtraceEvent: event_name = 1, field = 2 {name = 1,
     * str = 3, int = 4, uint = 5}). The Adreno driver's `kgsl_pwrlevel` (freq in Hz, on every power
     * level change) and any other kgsl event carrying a clock give the GPU clock; a `kgsl_clk`
     * "off" event does not.
     */
    private fun generic(r: Reader): Pair<String, Long?> {
        var name = "?"; var freq: Long? = null; var on: Long? = null
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when {
                f == 1 && w == 2 -> { val s = r.sub(); name = String(s.b, s.p, s.end - s.p, Charsets.UTF_8) }
                f == 2 && w == 2 -> {
                    val e = r.sub(); var key = ""; var v: Long? = null
                    while (e.more()) {
                        val t2 = e.varint(); val f2 = (t2 ushr 3).toInt(); val w2 = (t2 and 7).toInt()
                        when {
                            f2 == 1 && w2 == 2 -> { val s = e.sub(); key = String(s.b, s.p, s.end - s.p, Charsets.UTF_8) }
                            (f2 == 4 || f2 == 5) && w2 == 0 -> v = e.varint()
                            else -> e.skip(w2)
                        }
                    }
                    if (key == "freq" || key == "gpu_freq") freq = v
                    if (key == "on") on = v
                }
                else -> r.skip(w)
            }
        }
        val usable = name.startsWith("kgsl_") && on != 0L
        return name to (if (usable) freq else null)
    }

    /** power/clock_set_rate (name = 1, state = 2 in Hz): the clock's name and, for a GPU core clock, its rate. */
    private fun clockSetRate(r: Reader): Pair<String, Long?> {
        var name = "?"; var rate: Long? = null
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            when {
                f == 1 && w == 2 -> { val s = r.sub(); name = String(s.b, s.p, s.end - s.p, Charsets.UTF_8) }
                f == 2 && w == 0 -> rate = r.varint()
                else -> r.skip(w)
            }
        }
        return name to (if (isGpuClock(name)) rate else null)
    }

    /** Varint fields 1..[n] of a message (0 when absent). */
    private fun fields(r: Reader, n: Int): LongArray {
        val v = LongArray(n)
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            if (f in 1..n && w == 0) v[f - 1] = r.varint() else r.skip(w)
        }
        return v
    }

    private fun field(r: Reader, want: Int): Long? {
        var v: Long? = null
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            if (f == want && w == 0) v = r.varint() else r.skip(w)
        }
        return v
    }

    private fun sysStats(r: Reader, out: MutableList<Long>, keys: MutableSet<String>) {
        while (r.more()) {
            val tag = r.varint(); val f = (tag ushr 3).toInt(); val w = (tag and 7).toInt()
            if (f == 10 && w == 2) {
                val e = r.sub(); var key = ""; var value: Long? = null
                while (e.more()) {
                    val t2 = e.varint(); val f2 = (t2 ushr 3).toInt(); val w2 = (t2 and 7).toInt()
                    when {
                        f2 == 1 && w2 == 2 -> { val s = e.sub(); key = String(s.b, s.p, s.end - s.p, Charsets.UTF_8) }
                        f2 == 2 && w2 == 0 -> value = e.varint()
                        else -> e.skip(w2)
                    }
                }
                keys += key
                if (isGpuDevfreq(key)) value?.let { out += it }
            } else r.skip(w)
        }
    }
}

/**
 * Time-weighted GPU clock from [FreqPoint]s (a step function: the clock holds until the next
 * point). The highest clock ever seen is kept so the clock can be put against the maximum.
 */
class GpuFreqTracker(private val keepNs: Long = 30_000_000_000L) {
    /** The newest point older than [keepNs] is kept too: it is the clock still running when nothing changes. */
    private val points = ArrayList<FreqPoint>()
    var maxSeenMhz: Double? = null; private set
    /**
     * How long one point is trusted. With devfreq polling (every 0.5 s) a gap means missing data,
     * so 2 s. With clock-change events only, the clock really holds until the next event.
     */
    var holdNs: Long = 2_000_000_000L

    fun reset() { points.clear() }

    fun add(ps: List<FreqPoint>) {
        if (ps.isEmpty()) return
        points += ps
        points.sortBy { it.tNs }
        val newest = points.last().tNs
        // keep one point before the cut: it is the clock that was running at the start of the kept span
        val firstKept = points.indexOfFirst { it.tNs >= newest - keepNs }
        if (firstKept > 1) points.subList(0, firstKept - 1).clear()
        val m = ps.maxOf { it.mhz }
        if (m > (maxSeenMhz ?: 0.0)) maxSeenMhz = m
    }

    /** Average clock over [fromNs, toNs]; null when less than half of the span is known. */
    fun avgMhz(fromNs: Long, toNs: Long): Double? {
        val (known, sum) = integral(fromNs, toNs)
        return if (known > 0 && known * 2 >= toNs - fromNs) sum / known else null
    }

    /** (ns of [fromNs, toNs] whose clock is known, ∫ clock dt over them in MHz·ns). */
    fun integral(fromNs: Long, toNs: Long): Pair<Long, Double> {
        if (toNs <= fromNs || points.isEmpty()) return 0L to 0.0
        var known = 0L; var sum = 0.0
        // points are sorted: skip those that ended before the span
        var i = points.binarySearchBy(fromNs) { it.tNs }.let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)
        while (i < points.size && points[i].tNs < toNs) {
            val a = maxOf(points[i].tNs, fromNs)
            val hold = points[i].tNs + holdNs
            val b = minOf(points.getOrNull(i + 1)?.tNs ?: hold, hold, toNs)
            if (b > a) { known += b - a; sum += (b - a) * points[i].mhz }
            i++
        }
        return known to sum
    }

    /** Newest point time, to know how far the trace has been written. */
    val newestNs get() = points.lastOrNull()?.tNs
}

/**
 * GPU work periods from the trace (1.0.17), to weight the GPU clock by when the GPU was really busy.
 *
 * "GPU sức thực" used to be busy % × (average clock over the same seconds), which undercounts when
 * the GPU idles at a low clock and runs its work at a high one. With work periods it becomes
 * busy % × [busyWeightedMhz] / max: each period's busy share (active / length, spread evenly over
 * the period) weights the clock that was running during it. A period lasts at most about 1 s,
 * so the clock is still averaged inside a period; this is finer than the ~3 s of gpuwork, not exact.
 *
 * Which clock start/end use is not fixed by the tracepoint. The offset to the event timestamp
 * (CLOCK_BOOTTIME) is estimated as the smallest (emit time − end) of recent events: a period is
 * never emitted before it ends, and the smallest delay is close to zero. This holds whether the
 * driver uses BOOTTIME (offset ≈ 0) or MONOTONIC (offset = time spent asleep, constant while awake).
 */
class GpuWorkPeriods(private val keepNs: Long = 30_000_000_000L) {
    private val list = ArrayList<WorkPeriod>()
    var total = 0; private set

    fun reset() { list.clear(); total = 0 }

    fun add(ps: List<WorkPeriod>) {
        if (ps.isEmpty()) return
        // a period longer than 10 s or with more active time than its length is not trusted
        list += ps.filter { it.endNs - it.startNs in 1..10_000_000_000L }
        total += ps.size
        val newest = list.maxOfOrNull { it.tsNs } ?: return
        list.removeAll { it.tsNs < newest - keepNs }
    }

    /** Offset that maps the driver's period times to the trace clock (see the class comment). */
    fun offsetNs(): Long? = list.minOfOrNull { it.tsNs - it.endNs }

    /**
     * Clock weighted by GPU busy time over [fromNs, toNs] (trace clock), with every UID's work
     * counted; null when the periods there hold less than [minBusyNs] of busy time with a known clock.
     */
    fun busyWeightedMhz(fromNs: Long, toNs: Long, clock: GpuFreqTracker, minBusyNs: Long = 30_000_000L): Double? {
        val off = offsetNs() ?: return null
        var w = 0.0; var wf = 0.0
        for (p in list) {
            val s = p.startNs + off; val e = p.endNs + off
            val a = maxOf(s, fromNs); val b = minOf(e, toNs)
            if (b <= a) continue
            val density = (p.activeNs.toDouble() / (e - s)).coerceIn(0.0, 1.0)
            if (density <= 0.0) continue
            val (known, sum) = clock.integral(a, b)
            w += density * known; wf += density * sum
        }
        return if (w >= minBusyNs) wf / w else null
    }
}

/**
 * Reads the growing trace file a piece at a time: each call gets the output of
 * [com.opmonitor.performance.adb.PrivilegedShell.perfettoRead] (`SIZE n`, then the file from the
 * 4 KiB block holding [offset], in base64) and keeps only whole packets.
 */
class PerfettoTraceReader {
    var offset = 0L; private set
    val tracker = GpuFreqTracker()
    /** `power/gpu_work_period` events, when the driver emits them and traced_probes may record them. */
    val periods = GpuWorkPeriods()
    /** devfreq entries seen (all of them, so the scan and the log can show what the kernel calls the GPU). */
    var devfreqKeys: Set<String> = emptySet(); private set
    var points = 0; private set
    /** ftrace events seen so far, by kind. */
    val events = HashMap<String, Int>()
    /** The file cannot be decoded (or keeps growing without a whole packet): stop reading it. */
    var broken = false; private set

    fun reset() { offset = 0; tracker.reset(); periods.reset(); events.clear(); devfreqKeys = emptySet(); points = 0; broken = false }

    /** False when the trace file is gone (perfetto stopped). */
    fun ingest(out: String): Boolean {
        val lines = out.lines()
        val head = lines.indexOfFirst { it.startsWith("SIZE") }
        if (head < 0) return false
        val size = lines[head].substringAfter("SIZE").trim().toLongOrNull() ?: return false
        if (size < offset) { reset(); return true } // a new file: start over on the next read
        if (broken) return true
        val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(lines.drop(head + 1).joinToString("")) }.getOrNull() ?: return true
        val skip = (offset % 4096).toInt()
        if (bytes.size <= skip) return true
        val c = PerfettoGpuFreq.decode(bytes, skip)
        if (c.consumed == 0 && bytes.size - skip > 1_000_000) { broken = true; return true }
        offset += c.consumed
        points += c.points.size
        if (c.devfreqKeys.isNotEmpty()) devfreqKeys = devfreqKeys + c.devfreqKeys
        // without devfreq polling only clock changes arrive, and the clock holds between them
        // 1.0.21: 10 min, not 60 s: a game that keeps the GPU at one clock sends no event for a long time
        tracker.holdNs = if (devfreqKeys.any { PerfettoGpuFreq.isGpuDevfreq(it) }) 2_000_000_000L else 600_000_000_000L
        tracker.add(c.points)
        periods.add(c.periods)
        for ((k, v) in c.events) events[k] = (events[k] ?: 0) + v
        return true
    }
}

/** Maximum GPU clock by SoC (MHz) when the device does not let us read it. Estimates, labelled as such. */
object GpuMaxClock {
    private val table = mapOf("SM8750" to 1100.0, "SM8650" to 903.0, "SM8550" to 680.0)
    fun forSoc(soc: String?): Double? = soc?.let { s -> table.entries.firstOrNull { s.startsWith(it.key, true) }?.value }
}
