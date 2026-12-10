package com.opmonitor.performance.monitoring

/** Pure text parsers for shell outputs. All tolerate garbage and return null/empty instead of throwing. */

/** One snapshot of /proc/stat jiffy counters. Index -1 = aggregate "cpu" line. */
class ProcStat(val total: CpuTimes?, val cores: Map<Int, CpuTimes>) {
    class CpuTimes(val busy: Long, val all: Long)

    companion object {
        fun parse(text: String): ProcStat? {
            var total: CpuTimes? = null
            val cores = HashMap<Int, CpuTimes>()
            for (line in text.lineSequence()) {
                if (!line.startsWith("cpu")) continue
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 5) continue
                val nums = parts.drop(1).mapNotNull { it.toLongOrNull() }
                if (nums.size < 4) continue
                // user nice system idle iowait irq softirq steal (guest/guest_nice are already in user/nice)
                val fields = nums.take(8)
                val all = fields.sum()
                val idle = fields[3] + (fields.getOrNull(4) ?: 0)
                val t = CpuTimes(all - idle, all)
                val name = parts[0]
                if (name == "cpu") total = t else name.removePrefix("cpu").toIntOrNull()?.let { cores[it] = t }
            }
            if (total == null && cores.isEmpty()) return null
            return ProcStat(total, cores)
        }

        /** Usage % between two snapshots; null when counters did not advance (or went backwards). */
        fun usage(a: CpuTimes?, b: CpuTimes?): Double? {
            if (a == null || b == null) return null
            val dAll = b.all - a.all
            val dBusy = b.busy - a.busy
            if (dAll <= 0 || dBusy < 0) return null
            return (dBusy * 100.0 / dAll).coerceIn(0.0, 100.0)
        }
    }
}

/** CPU clusters from cpufreq policies: "policy<N> <related_cpus> <cpuinfo_max_freq kHz>". */
data class CpuCluster(val policy: Int, val cpus: List<Int>, val maxKhz: Long?)

object CpuTopologyParser {
    fun parse(text: String): List<CpuCluster> {
        val out = ArrayList<CpuCluster>()
        for (line in text.lineSequence()) {
            val m = Regex("policy(\\d+)\\s+([0-9 ]+?)\\s+(\\d+)\\s*$").find(line.trim()) ?: continue
            val cpus = m.groupValues[2].trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
            if (cpus.isEmpty()) continue
            out += CpuCluster(m.groupValues[1].toInt(), cpus, m.groupValues[3].toLongOrNull())
        }
        return out.sortedBy { it.policy }
    }

    /** Highest max-frequency cluster is "prime"; if all equal (or unknown) there is none. */
    fun primeCluster(clusters: List<CpuCluster>): CpuCluster? {
        if (clusters.size < 2) return null
        val best = clusters.maxByOrNull { it.maxKhz ?: -1 } ?: return null
        val second = clusters.filter { it !== best }.maxOfOrNull { it.maxKhz ?: -1 } ?: return null
        return if ((best.maxKhz ?: -1) > second) best else null
    }
}

/**
 * `dumpsys SurfaceFlinger --latency <layer>`: first line refresh period (ns), then rows
 * "desiredPresent actualPresent frameReady" (ns, CLOCK_MONOTONIC), oldest first. Two producers:
 * - FrameTracker (Android ≤15, and 16 without `deprecate_frame_tracker`): always 127 rows, the
 *   last 127 frames of the layer; rows of zeros are empty slots.
 * - FrameTimeline (Android 16 with that flag): only this layer's frames among the last 64
 *   display frames, no zero rows. The window is then ~0.5 s at 120 Hz ([shortWindow]).
 * INT64_MAX means the present fence has not signalled yet.
 */
class SfLatency(
    val refreshPeriodNs: Long?, val presentNs: LongArray, val rows: Int, val pending: Int, val slots: Int,
    /** Rows came from FrameTimeline's short display-frame window instead of FrameTracker. */
    val shortWindow: Boolean = false,
) {
    /** No frame table at all: the name matched no layer (or, on FrameTimeline, no recent frame). */
    val layerMissing get() = slots == 0

    companion object {
        private const val PENDING = Long.MAX_VALUE
        /** FrameTracker prints NUM_FRAME_RECORDS - 1 = 127 rows; anything clearly shorter is FrameTimeline. */
        const val LEGACY_SLOTS = 120

        fun parse(text: String): SfLatency {
            var refresh: Long? = null
            val triples = ArrayList<LongArray>()
            var zeroRows = 0
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val parts = line.split(Regex("\\s+"))
                if (parts.size == 1) { if (refresh == null) refresh = parts[0].toLongOrNull(); continue }
                if (parts.size < 3) continue
                val desired = parts[0].toLongOrNull() ?: continue
                val actual = parts[1].toLongOrNull() ?: continue
                val ready = parts[2].toLongOrNull() ?: continue
                if (desired == 0L && actual == 0L && ready == 0L) zeroRows++
                triples += longArrayOf(desired, actual, ready)
            }
            val slots = triples.size
            val timeline = slots in 1 until LEGACY_SLOTS && zeroRows == 0
            val presents = ArrayList<Long>()
            var rows = 0; var pending = 0
            for ((desired, actual, ready) in triples) {
                if (desired == 0L && actual == 0L && ready == 0L) continue
                rows++
                // Prefer the actual present time. FrameTracker may lack it on some HWC paths, so
                // fall back to the desired present there; FrameTimeline rows without an actual
                // present are not shown frames. Pending fences are skipped until the next poll.
                val t = when {
                    actual == PENDING || ready == PENDING -> { pending++; continue }
                    actual > 0 -> actual
                    !timeline && desired in 1 until PENDING -> desired
                    else -> continue
                }
                presents += t
            }
            presents.sort()
            return SfLatency(refresh, presents.toLongArray(), rows, pending, slots, timeline)
        }
    }
}

/** Picks candidate game layers for [pkg] from `dumpsys SurfaceFlinger --list`. */
object LayerResolver {
    private val containerHints = listOf("Background for", "Bounds for", "ActivityRecord{", "Task=", "WindowToken",
        "Splash Screen", "Letterbox", "Dim layer", "animation-leash", "Surface(name=")

    private val debugFieldMarkers = listOf(" parentId=", " relativeParentId=", " !handle", " z=", " layerStack=")

    /**
     * Layer name from one `--list` line. Android 14 and older print the bare name. Android 15+
     * (new SurfaceFlinger front end) prints `RequestedLayerState{<name> parentId=12 z=1}`, but
     * `--latency` still matches only the bare name, so the wrapper and the debug fields are removed.
     */
    fun nameOf(line: String): String {
        var s = line.trim()
        if (s.startsWith("RequestedLayerState{")) {
            s = s.removePrefix("RequestedLayerState{")
            val cut = debugFieldMarkers.mapNotNull { m -> s.indexOf(m).takeIf { it >= 0 } }.minOrNull()
            s = (if (cut != null) s.substring(0, cut) else s.removeSuffix("}")).trim()
        }
        return s
    }

    /**
     * Android 15+ names carry the window token hash first, e.g.
     * `70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity](BLAST)#255104`,
     * so markers are matched anywhere in the name, not only at its start.
     */
    fun candidates(listOutput: String, pkg: String): List<String> {
        val scored = ArrayList<Pair<String, Int>>()
        val window = Regex("(^|\\s)" + Regex.escape(pkg) + "/")
        for (raw in listOutput.lineSequence()) {
            val name = nameOf(raw)
            if (name.isEmpty() || !name.contains(pkg)) continue
            if (containerHints.any { name.contains(it) }) continue
            var score = 0
            if (name.contains("SurfaceView[") || name.contains("SurfaceView -")) score += 50
            if (name.contains("BLAST")) score += 20
            if (window.containsMatchIn(name)) score += 10
            if (name.contains("(BLAST Consumer)")) score += 5
            scored += name to score
        }
        return scored.sortedByDescending { it.second }.map { it.first }.distinct()
    }

    /** Shell-quotes a layer name for the whitelisted --latency command; rejects control characters. */
    fun quote(name: String): String? {
        if (name.isEmpty() || name.length > 512 || name.any { it < ' ' || it == '\u007f' }) return null
        return "'" + name.replace("'", "'\\''") + "'"
    }
}

/**
 * `service call SurfaceFlinger 1013` (debug transaction, allowed for the shell uid): the display's
 * page-flip counter, i.e. how many frames SurfaceFlinger has composited and presented.
 * Output looks like `Result: Parcel(0001e240   '@...')`.
 */
object FlipParser {
    private val re = Regex("Parcel\\(\\s*([0-9a-fA-F]{8})(?:\\s+([0-9a-fA-F]{8}))?")
    fun parse(text: String): Long? {
        val m = re.find(text) ?: return null
        val a = m.groupValues[1].toLong(16)
        val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.toLong(16)
        // Some builds prefix a status word (0); the counter itself is never 0 after boot.
        return if (a == 0L && b != null) b else a
    }
}

/** `dumpsys thermalservice`: HAL temperatures with their declared types. */
class ThermalSnapshot(val status: Int?, val temps: List<Temp>) {
    data class Temp(val name: String, val type: Int, val celsius: Double)

    fun maxOfType(type: Int): Double? = temps.filter { it.type == type }.maxOfOrNull { it.celsius }

    companion object {
        const val TYPE_CPU = 0; const val TYPE_GPU = 1; const val TYPE_BATTERY = 2; const val TYPE_SKIN = 3; const val TYPE_SOC = 13
        private val re = Regex("Temperature\\{mValue=(-?[0-9.]+), mType=(-?\\d+), mName=([^,]+), mStatus=(-?\\d+)")

        fun parse(text: String): ThermalSnapshot {
            val status = Regex("Thermal Status:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
            // Prefer the live HAL section; fall back to cached values.
            val hal = text.substringAfter("Current temperatures from HAL:", "").substringBefore("Current cooling devices", "")
            val section = if (hal.isNotBlank()) hal else text
            val temps = re.findAll(section).mapNotNull { m ->
                val v = m.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
                if (v.isNaN() || v < -40 || v > 150) return@mapNotNull null
                Temp(m.groupValues[3].trim(), m.groupValues[2].toInt(), v)
            }.distinctBy { it.name }.toList()
            return ThermalSnapshot(status, temps)
        }

        fun typeName(type: Int) = when (type) {
            TYPE_CPU -> "CPU"; TYPE_GPU -> "GPU"; TYPE_BATTERY -> "Pin"; TYPE_SKIN -> "Vỏ máy (skin)"
            4 -> "Cổng USB"; 5 -> "Khuếch đại sóng"; 9 -> "NPU"; 11 -> "Màn hình"; 12 -> "Modem"
            TYPE_SOC -> "SoC"; 14 -> "Wi-Fi"; 15 -> "Camera"; 18 -> "Môi trường"; else -> "Loại $type"
        }
    }
}

/** GPU busy readers for the different kgsl / GPU-interface sysfs formats. */
object GpuParsers {
    /** "45 %", "45", "45%" -> 45.0 */
    fun percent(text: String): Double? {
        val v = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*%?\\s*$").find(text.trim().lineSequence().firstOrNull() ?: "")
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        return if (v in 0.0..100.0) v else null
    }

    /**
     * kgsl "gpubusy": "busy_time total_time" for the window since the previous read.
     * total == 0 means the GPU was power-collapsed (slumber) for the whole window -> 0 % busy.
     */
    fun gpubusy(text: String): Double? {
        val p = text.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (p.size < 2) return null
        val (busy, total) = p
        if (busy < 0 || total < 0) return null
        if (total == 0L) return if (busy == 0L) 0.0 else null
        return (busy * 100.0 / total).coerceIn(0.0, 100.0)
    }

    /** MediaTek GED "loading block idle": the first number is the load %. */
    fun first(text: String): Double? =
        text.trim().lineSequence().firstOrNull()?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }

    /** Busy % from a node of the given format (see PrivilegedShell.GpuNodes). */
    fun busy(format: String, text: String): Double? = when (format) { "gpubusy" -> gpubusy(text); "first" -> first(text); else -> percent(text) }

    /**
     * gpuclk in Hz, /sys/kernel/gpu/gpu_clock in MHz, Mali cur_freq in Hz or kHz -> MHz.
     * MediaTek prints "opp_index kHz", so the largest number on the first line is the clock.
     */
    fun clockMhz(text: String): Double? {
        val v = text.trim().lineSequence().firstOrNull()?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toDoubleOrNull() }?.maxOrNull() ?: return null
        return when {
            v <= 0 -> null
            v > 1_000_000 -> v / 1_000_000.0
            v > 5_000 -> v / 1_000.0
            else -> v
        }
    }
}

object ForegroundParser {
    private val re = Regex("(?:topResumedActivity|mResumedActivity|ResumedActivity)[:=]\\s*ActivityRecord\\{[^}]*?\\s(u\\d+\\s+)?([A-Za-z0-9_.]+)/")

    /** Package of the resumed activity from `dumpsys activity activities` output. */
    fun parse(text: String): String? = re.find(text)?.groupValues?.get(2)
}

/** Splits a combined tick script output into "@@SECTION" blocks. */
/**
 * Kernel thermal zones ("type value" lines, PrivilegedShell.THERMAL_ZONES) as a [ThermalSnapshot],
 * used for the temperature types the Thermal HAL does not report (1.0.27). Zone names are
 * vendor-specific; only names that clearly say CPU, GPU, skin or battery are used.
 */
object ThermalZones {
    fun celsius(raw: Double): Double? {
        val c = when { Math.abs(raw) >= 1000 -> raw / 1000.0; Math.abs(raw) > 200 -> raw / 10.0; else -> raw }
        return c.takeIf { it > 1.0 && it < 130.0 }
    }

    fun typeOf(zone: String): Int? {
        val z = zone.lowercase()
        return when {
            "gpu" in z || "g3d" in z -> ThermalSnapshot.TYPE_GPU
            "cpu" in z || z == "big" || z == "mid" || z == "little" || z == "lit" || z.startsWith("soc_max") || z.startsWith("soc-max") || z.startsWith("soc_thermal") -> ThermalSnapshot.TYPE_CPU
            "battery" in z || z == "batt_therm" || z == "bat_therm" -> ThermalSnapshot.TYPE_BATTERY
            "skin" in z || "quiet" in z || "xo-therm" in z || "xo_therm" in z || "mtktsap" in z || "shell" in z || "back_temp" in z -> ThermalSnapshot.TYPE_SKIN
            else -> null
        }
    }

    fun parse(text: String): ThermalSnapshot {
        val temps = text.lineSequence().mapNotNull { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size != 2) return@mapNotNull null
            val type = typeOf(p[0]) ?: return@mapNotNull null
            val c = p[1].toDoubleOrNull()?.let { celsius(it) } ?: return@mapNotNull null
            ThermalSnapshot.Temp(p[0], type, c)
        }.toList()
        return ThermalSnapshot(null, temps)
    }
}

object Sections {
    fun split(text: String): Map<String, String> {
        val out = LinkedHashMap<String, StringBuilder>()
        var cur: StringBuilder? = null
        val lines = text.lines().let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        for (line in lines) {
            if (line.startsWith("@@")) { cur = StringBuilder(); out[line.removePrefix("@@").trim()] = cur; continue }
            cur?.append(line)?.append('\n')
        }
        return out.mapValues { it.value.toString() }
    }
}

object GetpropParser {
    fun parse(text: String): Map<String, String> = Regex("^\\[([^\\]]+)]: \\[(.*)]$", RegexOption.MULTILINE)
        .findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
}

/**
 * 1.0.33 (root): kgsl `gpu_clock_stats` holds, for every clock level (highest first, same order as
 * `freq_table_mhz`), the GPU's cumulative busy time in µs. Two reads give how long the GPU was busy
 * at each clock in between, so busy % and the busy-weighted clock are exact, not sampled.
 */
object KgslClockStats {
    /** Clock table in MHz (freq_table_mhz is in MHz, gpu_available_frequencies in Hz). */
    fun table(text: String): List<Double>? {
        val v = text.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }.filter { it > 0 }
        if (v.size < 2) return null
        return v.map { if (it > 1_000_000) it / 1_000_000.0 else it }.takeIf { t -> t.all { it in 50.0..3000.0 } }
    }

    fun counters(text: String): List<Long>? {
        val line = text.trim().lineSequence().firstOrNull()?.trim() ?: return null
        val v = line.split(Regex("\\s+")).map { it.toLongOrNull() ?: return null }
        return v.takeIf { it.size >= 2 && it.all { x -> x >= 0 } }
    }

    data class Window(val busyPct: Double?, val busyMhz: Double?, val loadPct: Double?)

    /** Successive reads → busy % over the interval, busy-weighted clock, and busy × clock / [maxMhz]. */
    class Tracker(private val table: List<Double>) {
        private var prev: List<Long>? = null
        private var prevNs = 0L

        fun reset() { prev = null }

        fun update(counts: List<Long>, ns: Long, maxMhz: Double?): Window? {
            val p = prev; val dtNs = ns - prevNs
            prev = counts; prevNs = ns
            if (p == null || counts.size != table.size || p.size != counts.size || dtNs <= 0) return null
            val d = counts.indices.map { counts[it] - p[it] }
            if (d.any { it < 0 }) return null                      // counters were reset (GPU restarted)
            val busyUs = d.sum().toDouble()
            val dtUs = dtNs / 1000.0
            // more busy time than wall time means the unit is not µs on this kernel: keep only the clock
            val pct = (busyUs / dtUs * 100).takeIf { it <= 110 }?.coerceIn(0.0, 100.0)
            if (busyUs == 0.0) return Window(0.0, null, if (maxMhz != null) 0.0 else null)
            val mhz = d.indices.sumOf { d[it] * table[it] } / busyUs
            val load = if (pct != null && maxMhz != null && maxMhz > 0) (pct * mhz / maxMhz).coerceIn(0.0, 100.0) else null
            return Window(pct, mhz, load)
        }
    }
}
