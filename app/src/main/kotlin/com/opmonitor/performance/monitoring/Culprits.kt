package com.opmonitor.performance.monitoring

/**
 * Sources that tell WHY a frame was late, all read-only through the shell:
 *  - CPU clocks per cluster (`cpufreq/policy*`: average clock from `stats/time_in_state`, and the
 *    current ceiling `scaling_max_freq`, which thermal/power limits lower);
 *  - CPU time of each thread of the game (`/proc/<pid>/task/<tid>/schedstat`), so one saturated
 *    thread shows even when the CPU total looks idle;
 *  - pressure stall information (`/proc/pressure/{cpu,memory,io}`): how long tasks waited for
 *    CPU, memory reclaim or storage.
 */

/** Clock of one cpufreq policy over the last interval. */
data class ClusterClock(val policy: Int, val avgMhz: Double?, val capMhz: Double?)

/**
 * Output of [com.opmonitor.performance.adb.PrivilegedShell.CPU_FREQ]: a line
 * "P policyN <cur kHz> <scaling_max kHz>" followed by that policy's `time_in_state` rows
 * "<kHz> <time in 10 ms>".
 */
class CpuFreqDump(val cur: Map<Int, Long>, val cap: Map<Int, Long>, val timeInState: Map<Int, Map<Long, Long>>) {
    companion object {
        private val head = Regex("^P policy(\\d+)(?: (\\d+))?(?: (\\d+))?$")
        private val row = Regex("^(\\d+) (\\d+)$")

        fun parse(text: String): CpuFreqDump {
            val cur = HashMap<Int, Long>(); val cap = HashMap<Int, Long>(); val tis = HashMap<Int, HashMap<Long, Long>>()
            var policy = -1
            for (raw in text.lineSequence()) {
                val l = raw.trim().replace(Regex("\\s+"), " ")
                if (l.isEmpty()) continue
                val h = head.matchEntire(l)
                if (h != null) {
                    policy = h.groupValues[1].toInt()
                    h.groupValues[2].toLongOrNull()?.let { cur[policy] = it }
                    h.groupValues[3].toLongOrNull()?.let { cap[policy] = it }
                    continue
                }
                if (policy < 0) continue
                val r = row.matchEntire(l) ?: continue
                tis.getOrPut(policy) { HashMap() }[r.groupValues[1].toLong()] = r.groupValues[2].toLong()
            }
            return CpuFreqDump(cur, cap, tis)
        }
    }
}

/** Average clock between two dumps from `time_in_state` deltas; the current clock when that is missing. */
class CpuFreqTracker {
    private var prev: Map<Int, Map<Long, Long>> = emptyMap()

    fun reset() { prev = emptyMap() }

    fun update(d: CpuFreqDump): List<ClusterClock> {
        val out = ArrayList<ClusterClock>()
        for (p in (d.cur.keys + d.cap.keys + d.timeInState.keys).toSortedSet()) {
            val now = d.timeInState[p]
            val before = prev[p]
            var avg: Double? = null
            if (now != null && before != null) {
                var w = 0.0; var sum = 0.0
                for ((khz, t) in now) {
                    val dt = t - (before[khz] ?: 0L)
                    if (dt < 0) { w = 0.0; break } // counters reset (hotplug): no average this time
                    w += dt; sum += dt * khz.toDouble()
                }
                if (w > 0) avg = sum / w / 1000.0
            }
            if (avg == null) avg = d.cur[p]?.let { it / 1000.0 }
            out += ClusterClock(p, avg, d.cap[p]?.let { it / 1000.0 })
        }
        prev = d.timeInState
        return out
    }
}

/**
 * Output of [com.opmonitor.performance.adb.PrivilegedShell.threads]: "PID <pid>", then
 * `grep -H` lines "/proc/<pid>/task/<tid>/schedstat:<run ns> <wait ns> <slices>" and, every few
 * rounds, "/proc/<pid>/task/<tid>/comm:<name>". Without schedstat the stat lines
 * ("/proc/../stat:<tid> (<comm>) S … utime stime …", clock ticks) are used.
 */
class ThreadDump(val pid: Int?, val runNs: Map<Int, Long>, val names: Map<Int, String>) {
    companion object {
        private val path = Regex("^/proc/\\d+/task/(\\d+)/(schedstat|comm|stat):(.*)$")
        /** USER_HZ on Android (and every Linux ABI it ships on). */
        private const val NS_PER_TICK = 10_000_000L

        fun parse(text: String): ThreadDump {
            var pid: Int? = null
            val run = HashMap<Int, Long>(); val names = HashMap<Int, String>()
            for (raw in text.lineSequence()) {
                val l = raw.trimEnd()
                if (l.startsWith("PID ")) { pid = l.substring(4).trim().toIntOrNull(); continue }
                val m = path.matchEntire(l) ?: continue
                val tid = m.groupValues[1].toInt()
                val body = m.groupValues[3]
                when (m.groupValues[2]) {
                    "schedstat" -> body.trim().split(' ').firstOrNull()?.toLongOrNull()?.let { run[tid] = it }
                    "comm" -> names[tid] = body.trim()
                    "stat" -> {
                        val close = body.lastIndexOf(')')
                        val open = body.indexOf('(')
                        if (close < 0 || open < 0) continue
                        names.putIfAbsent(tid, body.substring(open + 1, close))
                        val f = body.substring(close + 2).split(' ')
                        // after "(comm) ": state ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime stime
                        val ut = f.getOrNull(11)?.toLongOrNull(); val st = f.getOrNull(12)?.toLongOrNull()
                        if (ut != null && st != null && tid !in run) run[tid] = (ut + st) * NS_PER_TICK
                    }
                }
            }
            return ThreadDump(pid, run, names)
        }
    }
}

/** The game's busiest thread over the last interval (100 % = one core all the time) and the game's share of all cores. */
data class ThreadLoad(val topPct: Double, val topName: String?, val gamePctOfAll: Double, val threads: Int)

class ThreadCpuTracker {
    private var pid: Int? = null
    private var prev: Map<Int, Long> = emptyMap()
    private var prevNs = 0L
    private val names = HashMap<Int, String>()
    /** No schedstat lines came back: ask for stat lines instead. */
    var useStat = false; private set
    var rounds = 0; private set

    fun reset() { pid = null; prev = emptyMap(); names.clear(); rounds = 0 }

    /** Whether the next round should also read thread names. */
    val wantNames get() = rounds % 5 == 0

    fun update(d: ThreadDump, tNs: Long, cores: Int): ThreadLoad? {
        rounds++
        if (d.pid == null) { reset(); return null }
        if (d.pid != pid) { pid = d.pid; prev = emptyMap(); names.clear() }
        if (d.runNs.isEmpty() && !useStat) { useStat = true; return null }
        names.putAll(d.names)
        val p = prev; val dt = tNs - prevNs
        prev = d.runNs; prevNs = tNs
        if (p.isEmpty() || dt <= 0 || dt > 6_000_000_000L) return null
        var topTid = -1; var top = 0L; var sum = 0L
        for ((tid, ns) in d.runNs) {
            val delta = ns - (p[tid] ?: continue) // a thread born in the interval has no baseline
            if (delta < 0) continue
            sum += delta
            if (delta > top) { top = delta; topTid = tid }
        }
        names.keys.retainAll(d.runNs.keys)
        return ThreadLoad((top * 100.0 / dt).coerceIn(0.0, 100.0), names[topTid],
            (sum * 100.0 / dt / maxOf(cores, 1)).coerceIn(0.0, 100.0), d.runNs.size)
    }
}

/** Stall time per second of wall time (ms/s) for CPU, memory and I/O ("some" lines of PSI). */
data class Pressure(val cpuMs: Double?, val memMs: Double?, val ioMs: Double?)

/** `grep -H '' /proc/pressure/{cpu,memory,io}`: "/proc/pressure/memory:some avg10=… total=<µs>". */
object PsiParser {
    private val line = Regex("^/proc/pressure/(cpu|memory|io):some .*total=(\\d+)")
    fun parse(text: String): Map<String, Long> =
        text.lineSequence().mapNotNull { line.find(it.trim()) }.associate { it.groupValues[1] to it.groupValues[2].toLong() }
}

class PsiTracker {
    private var prev: Map<String, Long> = emptyMap()
    private var prevNs = 0L

    fun reset() { prev = emptyMap() }

    fun update(totalsUs: Map<String, Long>, tNs: Long): Pressure? {
        val p = prev; val dt = tNs - prevNs
        prev = totalsUs; prevNs = tNs
        if (p.isEmpty() || totalsUs.isEmpty() || dt <= 0 || dt > 6_000_000_000L) return null
        fun ms(k: String): Double? {
            val a = p[k] ?: return null; val b = totalsUs[k] ?: return null
            if (b < a) return null
            return ((b - a) / 1000.0) / (dt / 1e9)
        }
        return Pressure(ms("cpu"), ms("memory"), ms("io"))
    }
}
