package com.opmonitor.performance.benchmark

import android.os.SystemClock
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.adb.PrivilegedShell
import com.opmonitor.performance.core.DiagLog
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.monitoring.CpuCluster
import com.opmonitor.performance.monitoring.CpuFreqDump
import com.opmonitor.performance.monitoring.CpuFreqPoint
import com.opmonitor.performance.monitoring.CpuLoadSampler
import com.opmonitor.performance.monitoring.CpuTopologyParser
import com.opmonitor.performance.monitoring.FreqPoint
import com.opmonitor.performance.monitoring.GpuFreqTracker
import com.opmonitor.performance.monitoring.PerfettoGpuFreq
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.locks.LockSupport

/**
 * The 1-minute benchmark (1.0.22). It does not produce a score to brag about: it measures what
 * this phone's hardware really does, and the app then uses those numbers for "% sức thực":
 *
 *  1. CPU, one thread flat out (8 s): throughput of the fastest core and the clock it reaches.
 *  2. CPU, one thread at 25 / 50 / 75 % duty in 4 ms cycles (15 s): the governor picks lower
 *     clocks, which gives throughput at several clocks = how performance really follows the clock.
 *  3. CPU, one thread per core (13 s): throughput of a core of each cluster (the weights used to
 *     add clusters up), and how much the phone throttles within seconds.
 *  4. GPU, a heavy off-screen scene (22 s): the highest GPU clock the phone reaches, which
 *     replaces the table guess as the 100 % mark of "GPU sức thực".
 *
 * Clocks come from a short perfetto trace (`power/cpu_frequency`, `power/gpu_frequency`): exact
 * clock changes with timestamps on the same clock the workers stamp their work bursts with.
 * Everything that cannot be measured is left empty, never guessed.
 */
class WorkKernel(seed: Int) {
    private val mem = IntArray(1 shl 20) { it * 31 + seed } // 4 MB: larger than L1/L2 per core, so memory matters a little, as in a game
    private var x = seed or 1
    private var acc = 0.0

    /** One fixed unit of work: integer mixing, a random memory read-modify-write and floating point. */
    fun batch(): Int {
        var s = x; var a = acc
        val m = mem
        for (i in 0 until 2000) {
            s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5)
            val idx = s and 0xFFFFF
            val v = m[idx]
            m[idx] = v + s
            a += Math.sqrt(((v and 0xFFFF) + 1).toDouble()) * 1.0000001
        }
        x = s; acc = a
        return s
    }
}

/** Work bursts of one worker thread: [start, end) on the trace clock, batches done, and the core it ran on. */
class BurstLog(capacity: Int = 40_000) {
    val start = LongArray(capacity); val end = LongArray(capacity); val ops = IntArray(capacity); val cpu = IntArray(capacity)
    @Volatile var n = 0; private set
    fun add(s: Long, e: Long, o: Int, c: Int) { val i = n; if (i >= start.size) return; start[i] = s; end[i] = e; ops[i] = o; cpu[i] = c; n = i + 1 }
}

/**
 * Runs [WorkKernel] in bursts of [workNs] separated by [idleNs] of sleep until [untilNs].
 * [clock] is `SystemClock.elapsedRealtimeNanos` on the phone (CLOCK_BOOTTIME, the trace clock).
 */
class Worker(private val clock: () -> Long, private val currentCpu: () -> Int) {
    val log = BurstLog()
    private val kernel = WorkKernel(System.identityHashCode(this))
    @Volatile var stop = false

    fun run(untilNs: Long, workNs: Long, idleNs: Long) {
        var cpu = currentCpu(); var sinceCpu = 0
        while (!stop) {
            val b0 = clock()
            if (b0 >= untilNs) break
            val until = minOf(b0 + workNs, untilNs)
            var ops = 0
            do { kernel.batch(); ops++ } while (clock() < until)
            val b1 = clock()
            if (++sinceCpu >= 25) { cpu = currentCpu(); sinceCpu = 0 } // reading /proc costs time: not on every burst
            log.add(b0, b1, ops, cpu)
            if (idleNs > 0) LockSupport.parkNanos(idleNs)
        }
    }
}

/** One measured point of the performance-vs-clock curve: median throughput of the bursts that ran near [mhz]. */
data class CurvePoint(val mhz: Double, val opsPerSec: Double, val bursts: Int)

/** Performance ∝ clock^alpha, fitted on [points]; [usable] when the fit is good enough to be applied. */
data class Curve(val points: List<CurvePoint>, val alpha: Double?, val r2: Double?, val usable: Boolean, val why: String)

object BenchMath {
    fun median(v: List<Double>): Double? = if (v.isEmpty()) null else v.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

    /** Step functions of each cluster's clock from the trace's cpu_frequency events (an event names one core of the cluster). */
    fun clusterClocks(points: List<CpuFreqPoint>, clusters: List<CpuCluster>): Map<Int, GpuFreqTracker> {
        val out = HashMap<Int, GpuFreqTracker>()
        for (cl in clusters) {
            val ps = points.filter { it.cpu in cl.cpus }.map { FreqPoint(it.tNs, it.mhz) }
            if (ps.isEmpty()) continue
            out[cl.policy] = GpuFreqTracker(keepNs = Long.MAX_VALUE / 4).apply { holdNs = 30_000_000_000L; add(ps) }
        }
        return out
    }

    /**
     * Throughput against the clock that was really running during each burst, for the bursts that
     * ran on [cluster]. Bursts are grouped in clock steps of 4 % of the hardware maximum; a group
     * needs [minBursts]. The fit is log(throughput) = alpha·log(clock) + b.
     */
    fun curve(logs: List<BurstLog>, cluster: CpuCluster, clock: GpuFreqTracker?, minBursts: Int = 20): Curve {
        val maxMhz = cluster.maxKhz?.let { it / 1000.0 } ?: return Curve(emptyList(), null, null, false, "không biết xung tối đa của cụm")
        if (clock == null) return Curve(emptyList(), null, null, false, "trace không có sự kiện xung CPU của cụm này")
        val bins = HashMap<Int, ArrayList<DoubleArray>>()
        for (l in logs) for (i in 0 until l.n) {
            if (l.cpu[i] !in cluster.cpus) continue
            val dur = l.end[i] - l.start[i]
            if (dur < 200_000L) continue
            val (known, sum) = clock.integral(l.start[i], l.end[i])
            if (known * 10 < dur * 9) continue
            val mhz = sum / known
            bins.getOrPut((mhz / maxMhz * 25).toInt()) { ArrayList() } += doubleArrayOf(mhz, l.ops[i] * 1e9 / dur)
        }
        val pts = bins.values.filter { it.size >= minBursts }.map { b ->
            CurvePoint(b.map { it[0] }.average(), median(b.map { it[1] })!!, b.size)
        }.sortedBy { it.mhz }
        if (pts.size < 4) return Curve(pts, null, null, false, "chỉ có ${pts.size} mức xung (cần 4): bộ điều xung không chịu chạy ở xung thấp")
        if (pts.last().mhz / pts.first().mhz < 1.4) return Curve(pts, null, null, false, "dải xung quá hẹp (%.0f–%.0f MHz)".format(pts.first().mhz, pts.last().mhz))
        val xs = pts.map { Math.log(it.mhz) }; val ys = pts.map { Math.log(it.opsPerSec) }
        val mx = xs.average(); val my = ys.average()
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for (i in xs.indices) { sxy += (xs[i] - mx) * (ys[i] - my); sxx += (xs[i] - mx) * (xs[i] - mx); syy += (ys[i] - my) * (ys[i] - my) }
        if (sxx <= 0 || syy <= 0) return Curve(pts, null, null, false, "không khớp được đường cong")
        val alpha = sxy / sxx
        val r2 = sxy * sxy / (sxx * syy)
        val ok = r2 >= 0.9 && alpha in 0.6..1.15
        return Curve(pts, alpha, r2, ok, if (ok) "khớp tốt" else "khớp kém (alpha %.2f, R² %.2f): không dùng".format(alpha, r2))
    }

    /** Batches per second of a log over [fromNs, toNs] of wall time, and the core it mostly ran on. */
    fun throughput(l: BurstLog, fromNs: Long, toNs: Long): Pair<Double, Int>? {
        var ops = 0L; val cpus = HashMap<Int, Int>()
        for (i in 0 until l.n) {
            if (l.start[i] < fromNs || l.end[i] > toNs) continue
            ops += l.ops[i]; cpus[l.cpu[i]] = (cpus[l.cpu[i]] ?: 0) + 1
        }
        if (ops == 0L || toNs <= fromNs) return null
        return ops * 1e9 / (toNs - fromNs) to cpus.maxByOrNull { it.value }!!.key
    }

    /**
     * Capacity of one core of each cluster at its hardware maximum clock, from the all-core phase:
     * the median throughput of the threads that ran on the cluster, scaled from the clock the
     * cluster ran at ([phaseMhz]) to its maximum with the fitted exponent ([alpha], 1 = linear).
     * Null unless every cluster was measured.
     */
    fun weights(perThread: List<Pair<Double, Int>>, clusters: List<CpuCluster>, phaseMhz: Map<Int, Double>, alpha: Double): Map<Int, Double>? {
        val out = HashMap<Int, Double>()
        for (cl in clusters) {
            val thr = median(perThread.filter { it.second in cl.cpus }.map { it.first }) ?: return null
            val max = cl.maxKhz?.let { it / 1000.0 } ?: return null
            val mhz = phaseMhz[cl.policy]?.takeIf { it > 0 } ?: return null
            out[cl.policy] = thr * Math.pow((max / mhz).coerceIn(1.0, 4.0), alpha)
        }
        return out
    }

    /** Weight per MHz of max clock must agree between clusters within a factor of 2: IPC differs, but not more. */
    fun weightsSane(w: Map<Int, Double>, clusters: List<CpuCluster>): Boolean {
        val perMhz = clusters.map { cl -> (w[cl.policy] ?: return false) / ((cl.maxKhz ?: return false) / 1000.0) }
        return perMhz.all { it > 0 } && perMhz.max() / perMhz.min() <= 2.0
    }
}

/**
 * What "% sức thực" takes from a benchmark: the exponent of performance against clock, the
 * capacity of one core of each cluster, and the highest GPU clock reached. Missing parts fall
 * back to the old assumptions (linear, max clock as weight, table/seen GPU clock).
 */
class Calibration(val alpha: Double?, val weights: Map<Int, Double>?, val gpuMaxMhz: Double?, val whenMs: Long) {
    companion object {
        fun parse(json: String): Calibration? = runCatching {
            if (json.isBlank()) return null
            val o = JSONObject(json)
            val w = o.optJSONObject("weights")?.let { j -> j.keys().asSequence().associate { it.toInt() to j.getDouble(it) } }?.takeIf { it.isNotEmpty() }
            Calibration(o.optDouble("alpha").takeIf { !it.isNaN() && o.optBoolean("alphaUsable") }?.coerceIn(0.6, 1.0), w,
                o.optDouble("gpuMaxMhz").takeIf { !it.isNaN() && it > 0 }, o.optLong("when"))
        }.getOrNull()
    }
}

class BenchResult(
    val whenMs: Long, val singleOps: Double?, val singleCpu: Int?, val multiOps: Double?, val perCluster: Map<Int, Double>,
    val throttle: Double?, val curve: Curve?, val curveCluster: Int?, val weights: Map<Int, Double>?, val cpuMaxSeen: Map<Int, Double>,
    val phaseMhz: Map<Int, Double>, val gpuFps: Double?, val gpuMaxMhz: Double?, val gpuAvgMhz: Double?, val gpuNote: String?,
    val thermalStart: Int?, val thermalEnd: Int?, val notes: List<String>, val events: Map<String, Int>,
) {
    fun toJson(): String {
        val o = JSONObject().put("when", whenMs).put("v", 1)
        singleOps?.let { o.put("singleOps", it) }; multiOps?.let { o.put("multiOps", it) }; throttle?.let { o.put("throttle", it) }
        curve?.alpha?.let { o.put("alpha", it) }; curve?.r2?.let { o.put("r2", it) }
        o.put("alphaUsable", curve?.usable == true).put("curveWhy", curve?.why ?: "")
        curve?.let { c -> o.put("curve", JSONArray().apply { for (p in c.points) put(JSONArray().put(p.mhz).put(p.opsPerSec).put(p.bursts)) }) }
        weights?.let { w -> o.put("weights", JSONObject().apply { for ((k, v) in w) put(k.toString(), v) }) }
        o.put("cpuMaxSeen", JSONObject().apply { for ((k, v) in cpuMaxSeen) put(k.toString(), v) })
        o.put("perCluster", JSONObject().apply { for ((k, v) in perCluster) put(k.toString(), v) })
        gpuFps?.let { o.put("gpuFps", it) }; gpuMaxMhz?.let { o.put("gpuMaxMhz", it) }; gpuAvgMhz?.let { o.put("gpuAvgMhz", it) }
        o.put("summary", summary())
        return o.toString()
    }

    /** What the user reads after the run (Vietnamese, a few short lines), also kept with the result. */
    fun summary(): String = short(whenMs, singleOps, multiOps, throttle, gpuFps, gpuMaxMhz, weights != null, curve?.usable == true)

    /** Everything, for the diagnostic log (the screen shows only [summary]). */
    fun details(): String {
        val sb = StringBuilder(summary().replace('\n', ' '))
        singleCpu?.let { sb.append(" · 1 luồng trên cpu$it") }
        if (perCluster.isNotEmpty()) sb.append(" · mỗi nhân theo cụm " + perCluster.entries.sortedBy { it.key }.joinToString(" ") { "p${it.key}=${Fmt.n(it.value, 0)}" })
        if (cpuMaxSeen.isNotEmpty()) sb.append(" · xung CPU cao nhất " + cpuMaxSeen.entries.sortedBy { it.key }.joinToString(" ") { "p${it.key}=${Fmt.n(it.value, 0)}" })
        curve?.let { c -> sb.append(" · đường xung: " + (c.alpha?.let { "^%.2f R² %.2f %d mức".format(it, c.r2 ?: 0.0, c.points.size) } ?: "") + " " + c.why) }
        gpuAvgMhz?.let { sb.append(" · GPU TB ${Fmt.n(it, 0)} MHz") }
        gpuNote?.let { sb.append(" · $it") }
        if (thermalStart != null && thermalEnd != null) sb.append(" · mức nhiệt $thermalStart→$thermalEnd")
        for (n in notes) sb.append(" · $n")
        return sb.toString()
    }

    companion object {
        fun short(whenMs: Long, single: Double?, multi: Double?, throttle: Double?, gpuFps: Double?, gpuMaxMhz: Double?, weights: Boolean, curve: Boolean): String {
            val used = listOfNotNull("xung GPU".takeIf { gpuMaxMhz != null }, "sức từng cụm nhân".takeIf { weights }, "đường xung".takeIf { curve })
            return "Đo lúc ${Fmt.dateTime(whenMs)}\n" +
                "CPU: 1 nhân ${single?.let { Fmt.n(it, 0) } ?: "—"} · đa nhân ${multi?.let { Fmt.n(it, 0) } ?: "—"} điểm/giây\n" +
                (throttle?.let { "Giữ sức sau 13 giây: %.0f %%\n".format(it * 100) } ?: "") +
                "GPU: " + (gpuFps?.let { "%.1f khung/giây".format(it) } ?: "không chạy được") + (gpuMaxMhz?.let { " · tối đa ${Fmt.n(it, 0)} MHz" } ?: "") + "\n" +
                (if (used.isEmpty()) "Chưa có số nào đủ tin để dùng." else "Dùng cho sức thực: " + used.joinToString(", ") + ".")
        }

        /** [short] from a stored result (older results kept a long text). */
        fun shortFromJson(json: String): String? = runCatching {
            if (json.isBlank()) return null
            val o = JSONObject(json)
            fun d(k: String) = o.optDouble(k).takeIf { !it.isNaN() }
            short(o.optLong("when"), d("singleOps"), d("multiOps"), d("throttle"), d("gpuFps"), d("gpuMaxMhz"),
                o.optJSONObject("weights")?.length()?.let { it > 0 } == true, o.optBoolean("alphaUsable"))
        }.getOrNull()
    }
}

/** Runs the benchmark on its own thread; [progress] gets a short Vietnamese status line. */
class BenchmarkRunner(private val app: OpmApp, private val progress: (String) -> Unit) {
    @Volatile var cancelled = false
    private val clock: () -> Long = { SystemClock.elapsedRealtimeNanos() }

    private fun currentCpu(): Int = runCatching {
        // field 39 of /proc/<pid>/task/<tid>/stat is the core the thread last ran on
        val s = java.io.File("/proc/self/task/${android.os.Process.myTid()}/stat").readText()
        s.substring(s.lastIndexOf(')') + 2).split(' ')[36].toInt()
    }.getOrDefault(-1)

    private fun sh(cmd: String, timeoutMs: Long = 8000): String? = runCatching { app.adb.exec(cmd, timeoutMs) }.getOrNull()

    private fun phase(name: String, seconds: Double, workers: List<Worker>, workNs: Long, idleNs: Long): Pair<Long, Long> {
        progress(name)
        val t0 = clock(); val t1 = t0 + (seconds * 1e9).toLong()
        val threads = workers.map { w -> Thread({ w.run(t1, workNs, idleNs) }, "opm-bench").apply { start() } }
        for (t in threads) t.join()
        return t0 to clock()
    }

    fun run(): BenchResult? {
        val notes = ArrayList<String>()
        if (!app.adb.connected) { progress("Cần kết nối gỡ lỗi không dây để đọc xung"); return null }
        val clusters = sh(PrivilegedShell.CPU_TOPOLOGY)?.let { CpuTopologyParser.parse(it) } ?: emptyList()
        if (clusters.isEmpty()) { progress("Không đọc được cụm CPU"); return null }
        val cores = clusters.sumOf { it.cpus.size }
        val pm = app.getSystemService(android.os.PowerManager::class.java)
        val thermal0 = runCatching { pm.currentThermalStatus }.getOrNull()

        progress("Chuẩn bị trace…")
        val started = sh(PrivilegedShell.PERFETTO_START_BENCH) ?: ""
        val traceOn = Regex("PID (\\d+)").containsMatchIn(started) || Regex("FILE (\\d+)").containsMatchIn(started)
        if (!traceOn) notes += "Không chạy được trace nên không có xung chính xác: ${started.trim().take(120).replace('\n', ' ')}"

        fun tis() = sh(PrivilegedShell.CPU_FREQ)?.let { CpuFreqDump.parse(it).timeInState }
        fun avgMhz(a: Map<Int, Map<Long, Long>>?, b: Map<Int, Map<Long, Long>>?): Map<Int, Double> =
            clusters.mapNotNull { cl -> CpuLoadSampler.avgMhz(a?.get(cl.policy), b?.get(cl.policy))?.let { cl.policy to it } }.toMap()

        // warm-up: JIT-compile the kernel and let the governor wake up (not measured)
        val solo = Worker(clock, ::currentCpu)
        phase("Khởi động (2 s)…", 2.0, listOf(Worker(clock, ::currentCpu)), 50_000_000L, 0L)
        if (cancelled) return abort()

        val single = phase("1/4 · CPU 1 luồng chạy hết sức (8 s)", 8.0, listOf(solo), 50_000_000L, 0L)
        if (cancelled) return abort()
        val duty = Worker(clock, ::currentCpu)
        for ((pct, work, idle) in listOf(Triple(25, 1_000_000L, 3_000_000L), Triple(50, 2_000_000L, 2_000_000L), Triple(75, 3_000_000L, 1_000_000L))) {
            phase("2/4 · CPU 1 luồng ở mức tải $pct % (5 s)", 5.0, listOf(duty), work, idle)
            if (cancelled) return abort()
        }
        val tisA = tis()
        val all = List(cores) { Worker(clock, ::currentCpu) }
        val multi = phase("3/4 · CPU mọi nhân chạy hết sức (13 s)", 13.0, all, 50_000_000L, 0L)
        val tisB = tis()
        if (cancelled) return abort()
        val multiMhzTis = avgMhz(tisA, tisB)

        progress("4/4 · GPU vẽ cảnh nặng ngoài màn hình (22 s)")
        val gpuT0 = clock()
        val gpu = GpuScene.run(22_000L) { cancelled }
        val gpuT1 = clock()
        if (cancelled) return abort()

        progress("Đọc trace và tính kết quả…")
        Thread.sleep(1500) // the trace is written to its file once a second
        var gpuPoints: List<FreqPoint> = emptyList(); var cpuPoints: List<CpuFreqPoint> = emptyList(); var events: Map<String, Int> = emptyMap()
        if (traceOn) {
            // 1 MiB per shell reply (a reply is cut at 4 MiB), at most 32 MiB
            val all = java.io.ByteArrayOutputStream()
            for (k in 0 until 32) {
                val out = sh(PrivilegedShell.perfettoRead(k * 1_048_576L, 256), 20_000) ?: break
                val part = runCatching { java.util.Base64.getMimeDecoder().decode(out.lines().dropWhile { !it.startsWith("SIZE") }.drop(1).joinToString("")) }.getOrNull() ?: break
                all.write(part)
                if (part.size < 1_048_576) break
            }
            val bytes = all.toByteArray()
            if (bytes.isEmpty()) notes += "Không đọc được tệp trace"
            else { val c = PerfettoGpuFreq.decode(bytes); gpuPoints = c.points; cpuPoints = c.cpuPoints; events = c.events }
        }
        sh(PrivilegedShell.PERFETTO_STOP, 4000)

        // --- CPU ---
        val clocks = BenchMath.clusterClocks(cpuPoints, clusters)
        if (traceOn && cpuPoints.isEmpty()) notes += "Trace không có sự kiện xung CPU (máy không cho ghi power/cpu_frequency): không có đường hiệu năng theo xung"
        val singleThr = BenchMath.throughput(solo.log, single.first + 1_000_000_000L, single.second)
        val perThread = all.mapNotNull { BenchMath.throughput(it.log, multi.first + 2_000_000_000L, multi.second) }
        val multiOps = perThread.sumOf { it.first }.takeIf { perThread.isNotEmpty() }
        val first = all.mapNotNull { BenchMath.throughput(it.log, multi.first + 500_000_000L, multi.first + 3_500_000_000L) }.sumOf { it.first }
        val last = all.mapNotNull { BenchMath.throughput(it.log, multi.second - 3_000_000_000L, multi.second) }.sumOf { it.first }
        val perCluster = clusters.mapNotNull { cl -> BenchMath.median(perThread.filter { it.second in cl.cpus }.map { it.first })?.let { cl.policy to it } }.toMap()
        // the curve is fitted on the cluster the single thread lived on
        val home = clusters.firstOrNull { singleThr?.second in it.cpus }
        val curve = home?.let { BenchMath.curve(listOf(solo.log, duty.log), it, clocks[it.policy]) }
        val phaseMhz = clusters.mapNotNull { cl ->
            val fromTrace = clocks[cl.policy]?.avgMhz(multi.first + 2_000_000_000L, multi.second)
            (fromTrace ?: multiMhzTis[cl.policy])?.let { cl.policy to it }
        }.toMap()
        val alpha = curve?.takeIf { it.usable }?.alpha?.coerceIn(0.6, 1.0) ?: 1.0
        var weights = BenchMath.weights(perThread, clusters, phaseMhz, alpha)
        if (weights == null) notes += "Không đo được đủ mọi cụm nhân (luồng không trải đều) nên giữ trọng số theo xung tối đa"
        else if (!BenchMath.weightsSane(weights, clusters)) { weights = null; notes += "Trọng số cụm nhân đo được lệch quá xa tỉ lệ xung tối đa (luồng bị dồn nhân hoặc máy bóp xung) nên không dùng" }
        val cpuMaxSeen = clusters.mapNotNull { cl -> cpuPoints.filter { it.cpu in cl.cpus }.maxOfOrNull { it.mhz }?.let { cl.policy to it } }.toMap()
        for (cl in clusters) {
            val hw = cl.maxKhz?.let { it / 1000.0 } ?: continue
            val seen = cpuMaxSeen[cl.policy] ?: continue
            if (seen < hw * 0.97) notes += "policy${cl.policy} chỉ lên tới %.0f / %.0f MHz: máy đang giới hạn xung (nhiệt, tiết kiệm pin hoặc chính sách cho app thường)".format(seen, hw)
        }

        // --- GPU ---
        val gt = GpuFreqTracker(keepNs = Long.MAX_VALUE / 4).apply { holdNs = 30_000_000_000L; add(gpuPoints) }
        val inPhase = gpuPoints.filter { it.tNs in gpuT0..gpuT1 }
        val gpuMax = inPhase.maxOfOrNull { it.mhz }
        val gpuAvg = gt.avgMhz(gpuT0 + 2_000_000_000L, gpuT1)
        if (gpu.fps != null && gpuMax == null) notes += "GPU chạy cảnh thử nhưng trace không có sự kiện đổi xung trong lúc đó (xung có thể đã đứng yên ở một mức)"

        val r = BenchResult(System.currentTimeMillis(), singleThr?.first, singleThr?.second, multiOps, perCluster,
            if (first > 0 && last > 0) last / first else null, curve, home?.policy, weights, cpuMaxSeen, phaseMhz,
            gpu.fps, gpuMax, gpuAvg, gpu.note, thermal0, runCatching { pm.currentThermalStatus }.getOrNull(), notes, events)
        DiagLog.i("bench", r.details().take(1500))
        DiagLog.i("bench", "Sự kiện trace: " + events.entries.joinToString { "${it.key}×${it.value}" }.take(300).ifEmpty { "không có" })
        return r
    }

    /**
     * The whole run with its side effects: stops the background trace, runs, saves the result as
     * the calibration and restarts the trace when the overlay is shown. Blocking, about 1 minute.
     */
    fun runAndSave(): BenchResult? {
        val e = app.engine
        if (e.running) { progress("Đang đo một phiên: hãy dừng đo trước khi chạy benchmark"); return null }
        if (e.benchRunning) return null
        e.benchRunning = true
        try {
            e.releaseTrace()
            val r = runCatching { run() }.getOrElse { DiagLog.e("bench", "Benchmark lỗi", it); progress("Lỗi: ${it.message}"); null } ?: return null
            app.prefs.benchJson = r.toJson()
            r.gpuMaxMhz?.let { if (it > app.prefs.gpuMaxSeenMhz && it < 3000) app.prefs.gpuMaxSeenMhz = Math.ceil(it).toInt() }
            e.reloadCalibration()
            progress("Xong")
            return r
        } finally {
            e.benchRunning = false
            if (com.opmonitor.performance.service.MonitorService.instance != null) runCatching { e.prewarmTrace() }
        }
    }

    private fun abort(): BenchResult? { sh(PrivilegedShell.PERFETTO_STOP, 4000); progress("Đã hủy"); return null }
}
