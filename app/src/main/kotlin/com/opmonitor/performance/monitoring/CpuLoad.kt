package com.opmonitor.performance.monitoring

/**
 * "% sức thực" of the CPU (1.0.15): how much of the chip's full compute capacity was used,
 * estimated as busy time × clock / max clock, the same idea as the GPU's share of capacity.
 *
 * For every core: busy % (from /proc/stat) × average clock of its cluster over the same interval
 * (`time_in_state` deltas, else `scaling_cur_freq`) / the cluster's hardware max (`cpuinfo_max_freq`,
 * not `scaling_max_freq`, so a clock ceiling set by game mode or heat counts as unused capacity).
 * The chip value weights each core by its max clock: a 4.3 GHz prime core is worth more than a
 * 3.5 GHz one. Offline cores count as idle capacity.
 *
 * This is an ESTIMATE: performance is not exactly proportional to clock (memory stalls, IPC differ
 * between core types), and the average clock includes idle time at that clock.
 *
 * 1.0.17: in "Chuyên sâu" mode the period is cut into ~250 ms steps ([CpuLoadSampler]) and each
 * core's clock is weighted by its own busy time in every step ([compute]'s `coreMhz`), so a core
 * that runs flat out at a high clock for part of the period and idles at a low clock for the rest
 * is no longer averaged down. What happens inside a step (the governor changes clocks every few ms)
 * still cannot be seen without a full scheduler trace.
 *
 * Why not cpuidle: the cpuidle state `time` files only says how long each core slept, the same thing
 * /proc/stat's idle column says; neither says at which clock the core slept, so it cannot split
 * time_in_state into "busy" and "idle" parts.
 */
data class CpuLoad(val chip: Double?, val prime: Double?, val perf: Double?)

object CpuLoadCalc {
    /**
     * [coreMhz]: per core, its clock weighted by its busy time ([CpuLoadSampler]); a core missing
     * from it uses its cluster's time-averaged clock from [clocks]. [alpha] and [weights] come from
     * the 1-minute benchmark (benchmark/Benchmark.kt); null = the old assumptions.
     */
    fun compute(cores: DoubleArray?, clusters: List<CpuCluster>, prime: CpuCluster?, clocks: List<ClusterClock>,
                coreMhz: Map<Int, Double>? = null, alpha: Double? = null, weights: Map<Int, Double>? = null): CpuLoad {
        if (cores == null || clusters.isEmpty()) return CpuLoad(null, null, null)
        // 1.0.22 (benchmark): performance ∝ clock^alpha instead of ∝ clock, and a core of each cluster
        // weighs what it measured at full clock instead of its max clock. Both only when measured.
        val a = alpha?.takeIf { it > 0 && it < 1.0 }
        fun perf(r: Double) = if (a != null && r > 0) Math.pow(r, a) else r
        val wt = weights?.takeIf { ws -> clusters.all { (ws[it.policy] ?: 0.0) > 0 } }
        var used = 0.0; var capacity = 0.0
        val perCluster = HashMap<Int, Double>()
        for (cl in clusters) {
            val maxMhz = cl.maxKhz?.takeIf { it > 0 }?.let { it / 1000.0 } ?: return CpuLoad(null, null, null)
            val mhz = clocks.firstOrNull { it.policy == cl.policy }?.avgMhz
            val ratio = mhz?.let { perf((it / maxMhz).coerceIn(0.0, 1.0)) }
            val weight = wt?.get(cl.policy) ?: maxMhz
            var busyWork = 0.0; var n = 0
            for (c in cl.cpus) {
                n++
                val b = cores.getOrNull(c)?.takeIf { !it.isNaN() } ?: continue // offline: idle capacity
                if (b <= 0.0) continue
                val r = coreMhz?.get(c)?.let { perf((it / maxMhz).coerceIn(0.0, 1.0)) } ?: ratio ?: return CpuLoad(null, null, null)
                busyWork += b * r
            }
            if (n == 0) continue
            used += busyWork * weight
            capacity += n * 100.0 * weight
            perCluster[cl.policy] = busyWork / n
        }
        if (capacity <= 0) return CpuLoad(null, null, null)
        val chip = (used / capacity * 100.0).coerceIn(0.0, 100.0)
        val primeV = prime?.let { perCluster[it.policy] }
        val others = clusters.filter { it !== prime }
        // "Performance" = every other cluster, weighted by core count and max clock
        val perfV = if (prime == null) null else {
            var u = 0.0; var w = 0.0
            for (cl in others) { val v = perCluster[cl.policy] ?: continue; val k = cl.cpus.size * (wt?.get(cl.policy) ?: (cl.maxKhz ?: 0L).toDouble()); u += v * k; w += k }
            if (w > 0) u / w else null
        }
        return CpuLoad(chip, primeV, perfV)
    }
}

/**
 * Cuts the period between two system reads into the steps of the light reads in between
 * (/proc/stat + time_in_state, "Chuyên sâu" mode) and gives each core its clock weighted by
 * its busy time over those steps: Σ(busy jiffies × step clock) / Σ busy jiffies.
 * With one step per period this equals the period's time-averaged clock (the old way).
 */
class CpuLoadSampler {
    private var prevStat: ProcStat? = null
    private var prevTis: Map<Int, Map<Long, Long>> = emptyMap()
    private val busy = HashMap<Int, Long>()
    private val busyKnown = HashMap<Int, Long>()
    private val busyMhz = HashMap<Int, Double>()
    /** Steps since the last [take]. */
    var steps = 0; private set

    class Period(val steps: Int, val coreMhz: Map<Int, Double>)

    fun reset() { prevStat = null; prevTis = emptyMap(); clear() }

    private fun clear() { busy.clear(); busyKnown.clear(); busyMhz.clear(); steps = 0 }

    fun add(stat: ProcStat?, tis: Map<Int, Map<Long, Long>>, clusters: List<CpuCluster>) {
        if (stat == null) return
        val ps = prevStat; val pt = prevTis
        prevStat = stat; prevTis = tis
        if (ps == null) return
        steps++
        for (cl in clusters) {
            val mhz = avgMhz(pt[cl.policy], tis[cl.policy])
            for (c in cl.cpus) {
                val a = ps.cores[c] ?: continue
                val b = stat.cores[c] ?: continue
                val d = b.busy - a.busy
                if (d <= 0 || b.all - a.all <= 0) continue
                busy[c] = (busy[c] ?: 0L) + d
                if (mhz != null) {
                    busyKnown[c] = (busyKnown[c] ?: 0L) + d
                    busyMhz[c] = (busyMhz[c] ?: 0.0) + d * mhz
                }
            }
        }
    }

    /** The period that ends now; a core gets a clock only when at least 3/4 of its busy time had one. */
    fun take(): Period {
        val out = HashMap<Int, Double>()
        for ((c, b) in busy) {
            val k = busyKnown[c] ?: continue
            if (k > 0 && k * 4 >= b * 3) out[c] = busyMhz[c]!! / k
        }
        val p = Period(steps, out)
        clear()
        return p
    }

    companion object {
        /** Time-averaged clock (MHz) between two time_in_state snapshots; null when unknown or reset. */
        fun avgMhz(before: Map<Long, Long>?, now: Map<Long, Long>?): Double? {
            if (before == null || now == null) return null
            var w = 0L; var sum = 0.0
            for ((khz, t) in now) {
                val dt = t - (before[khz] ?: 0L)
                if (dt < 0) return null
                w += dt; sum += dt * khz.toDouble()
            }
            return if (w > 0) sum / w / 1000.0 else null
        }
    }
}

/** How many readings of the current session used each way of computing "% sức thực" (saved with it). */
class LoadMethodCounter {
    @Volatile var cpuDense = 0
    @Volatile var cpuCoarse = 0
    @Volatile var gpuWeighted = 0
    @Volatile var gpuWall = 0
    /** 1.0.33 (root): readings from kgsl busy time per clock level (a subset of [gpuWeighted]). */
    @Volatile var gpuKgsl = 0
    fun reset() { cpuDense = 0; cpuCoarse = 0; gpuWeighted = 0; gpuWall = 0; gpuKgsl = 0 }

    /** "dense 95%" style summary, "" when nothing was computed. */
    fun cpu(): String = share("dense", cpuDense, "coarse", cpuCoarse)
    fun gpu(): String = if (gpuKgsl * 2 >= gpuWeighted + gpuWall && gpuKgsl > 0) "kgsl ${gpuKgsl * 100 / (gpuWeighted + gpuWall)}%"
        else share("busy", gpuWeighted, "time", gpuWall)

    private fun share(a: String, na: Int, b: String, nb: Int): String {
        val n = na + nb
        if (n == 0) return ""
        return if (na * 2 >= n) "$a ${na * 100 / n}%" else "$b ${nb * 100 / n}%"
    }
}
