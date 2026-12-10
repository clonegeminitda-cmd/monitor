package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.StutterEvent
import com.opmonitor.performance.model.StutterKind

/** What a late frame most likely waited for, strongest evidence first. */
enum class Culprit(val vi: String) {
    MEMORY("Thiếu RAM"),
    IO("Chờ đọc bộ nhớ"),
    THREAD("Nghẽn một luồng"),
    GPU("GPU kín tải"),
    FREQ_LOW("Xung CPU chưa kịp tăng"),
    FREQ_CAP("Trần xung bị hạ"),
    CPU_WAIT("Tranh CPU"),
    THERMAL("Nhiệt cao"),
    NONE("Không thấy nghẽn phần cứng"),
    NO_DATA("Thiếu dữ liệu"),
}

data class CulpritResult(val main: Culprit, val all: List<Culprit>, val text: String)

/** Thresholds (unit-tested). */
data class CulpritConfig(
    val threadPct: Double = 90.0,
    /** GPU busy time, used when the GPU clock is unknown. */
    val gpuPct: Double = 95.0,
    /** Share of the GPU's full capacity (busy × clock / max): busy at a low clock is not saturation. */
    val gpuLoadPct: Double = 90.0,
    val memStallMs: Double = 20.0,
    val ioStallMs: Double = 50.0,
    /** CPU wait counts only when this high AND [cpuWaitRatio] times the 10 s before (games always queue a little). */
    val cpuWaitMs: Double = 100.0,
    val cpuWaitRatio: Double = 2.0,
    val clusterBusyPct: Double = 60.0,
    val lowClockFraction: Double = 0.6,
    val capFraction: Double = 0.85,
    /**
     * A lowered ceiling only limits when the cluster actually runs at it: busy, with its average
     * clock at least this share of the ceiling. A clock well below the ceiling was not held back by it.
     */
    val capPegFraction: Double = 0.9,
    val thermalStatus: Int = 2,
)

/**
 * Names suspects for each stutter event from the system samples around it (the second of the
 * event and the next one, because a sample describes the interval before it was taken).
 * Samples are taken about once per second, so a short spike is diluted: a suspect means "this
 * was saturated at that moment", never proof. When nothing was saturated the event is labelled
 * [Culprit.NONE]: typically the game itself (shader compilation, asset loading, its own logic),
 * which cannot be seen from outside without root.
 */
object CulpritAnalyzer {
    fun classify(ev: StutterEvent, seconds: List<SecondSample>, primeMaxMhz: Double?, perfMaxMhz: Double?,
                 cfg: CulpritConfig = CulpritConfig()): CulpritResult {
        val sec = (ev.tMs / 1000).toInt()
        val until = if (ev.kind == StutterKind.SUSTAINED_LOW) sec + maxOf(1, (ev.durationMs / 1000).toInt()) else sec + 1
        val win = seconds.filter { it.t in sec..until }
        if (win.isEmpty()) return CulpritResult(Culprit.NO_DATA, emptyList(), "Không có mẫu hệ thống tại thời điểm này.")
        fun max(f: (SecondSample) -> Double?) = win.mapNotNull(f).maxOrNull()
        fun min(f: (SecondSample) -> Double?) = win.mapNotNull(f).minOrNull()

        val found = ArrayList<Pair<Culprit, String>>()
        max { it.psiMemMs }?.takeIf { it >= cfg.memStallMs }?.let {
            found += Culprit.MEMORY to "hệ thống phải chờ dọn/nén RAM %.0f ms trong giây đó".format(it)
        }
        max { it.psiIoMs }?.takeIf { it >= cfg.ioStallMs }?.let {
            found += Culprit.IO to "chờ đọc/ghi bộ nhớ trong %.0f ms (thường là game nạp dữ liệu)".format(it)
        }
        win.filter { (it.threadPct ?: 0.0) >= cfg.threadPct }.maxByOrNull { it.threadPct!! }?.let {
            found += Culprit.THREAD to "luồng ${it.threadName ?: "của game"} chạy %.0f %% một nhân".format(it.threadPct)
        }
        if (win.any { it.gpuLoadPct != null }) {
            win.filter { (it.gpuLoadPct ?: 0.0) >= cfg.gpuLoadPct }.maxByOrNull { it.gpuLoadPct!! }?.let {
                found += Culprit.GPU to "GPU dùng %.0f %% sức tối đa (bận %s ở %s)".format(it.gpuLoadPct,
                    it.gpu?.let { g -> "%.0f %%".format(g) } ?: "?", it.gpuMhz?.let { f -> "%.0f MHz".format(f) } ?: "?")
            }
        } else max { it.gpu }?.takeIf { it >= cfg.gpuPct }?.let { found += Culprit.GPU to "GPU bận %.0f %% (không có xung GPU để xét)".format(it) }
        val low = ArrayList<String>()
        if (primeMaxMhz != null) win.firstOrNull { (it.cpuPrime ?: 0.0) >= cfg.clusterBusyPct && (it.freqPrimeMhz ?: Double.MAX_VALUE) <= cfg.lowClockFraction * primeMaxMhz }
            ?.let { low += "cụm Prime bận %.0f %% ở %.2f/%.2f GHz".format(it.cpuPrime, it.freqPrimeMhz!! / 1000, primeMaxMhz / 1000) }
        if (perfMaxMhz != null) win.firstOrNull { (it.cpuPerf ?: 0.0) >= cfg.clusterBusyPct && (it.freqPerfMhz ?: Double.MAX_VALUE) <= cfg.lowClockFraction * perfMaxMhz }
            ?.let { low += "cụm Performance bận %.0f %% ở %.2f/%.2f GHz".format(it.cpuPerf, it.freqPerfMhz!! / 1000, perfMaxMhz / 1000) }
        if (low.isNotEmpty()) found += Culprit.FREQ_LOW to low.joinToString("; ")
        if (primeMaxMhz != null) win.filter { s ->
            val cap = s.capPrimeMhz; val f = s.freqPrimeMhz
            cap != null && f != null && cap <= cfg.capFraction * primeMaxMhz &&
                (s.cpuPrime ?: 0.0) >= cfg.clusterBusyPct && f >= cfg.capPegFraction * cap
        }.minByOrNull { it.capPrimeMhz!! }?.let { s ->
            val cap = s.capPrimeMhz!!
            // a ceiling that never moved all session is the game mode's limit, not heat at this moment
            val sessionCaps = seconds.mapNotNull { it.capPrimeMhz }
            val fixed = sessionCaps.isNotEmpty() && sessionCaps.max() - sessionCaps.min() < 1.0
            found += Culprit.FREQ_CAP to ("cụm Prime bận %.0f %% chạy sát trần %.2f/%.2f GHz (" +
                (if (fixed) "trần cố định cả phiên, thường do chế độ game" else "trần bị hạ lúc này: nhiệt hoặc giới hạn nguồn") + ")")
                .format(s.cpuPrime, cap / 1000, primeMaxMhz / 1000)
        }
        val wait = max { it.psiCpuMs }
        val base = seconds.filter { it.t in (sec - 10) until sec }.mapNotNull { it.psiCpuMs }.takeIf { it.size >= 3 }?.average()
        if (wait != null && base != null && wait >= cfg.cpuWaitMs && wait >= cfg.cpuWaitRatio * base)
            found += Culprit.CPU_WAIT to "tác vụ phải xếp hàng chờ CPU %.0f ms (thường %.0f ms)".format(wait, base)
        win.mapNotNull { it.thermalStatus }.maxOrNull()?.takeIf { it >= cfg.thermalStatus }?.let {
            found += Culprit.THERMAL to "hệ thống báo nhiệt mức $it"
        }

        if (found.isNotEmpty()) {
            found.sortBy { it.first.ordinal }
            return CulpritResult(found[0].first, found.map { it.first },
                found.joinToString("; ") { it.second }.replaceFirstChar { it.uppercase() } + ".")
        }
        val any = win.any { it.threadPct != null || it.psiMemMs != null || it.freqPrimeMhz != null || it.gpu != null || it.cpuMaxCore != null }
        return if (any) CulpritResult(Culprit.NONE, emptyList(),
            "CPU, GPU, RAM và bộ nhớ không nghẽn lúc này" + (max { it.threadPct }?.let { " (luồng nặng nhất %.0f %%)".format(it) } ?: "") +
                ". Thường do chính game: nạp shader, nạp dữ liệu hoặc xử lý của game.")
        else CulpritResult(Culprit.NO_DATA, emptyList(), "Phiên này chưa có dữ liệu nghi phạm (đo bằng bản cũ hoặc máy chặn nguồn).")
    }

    /** Number of events per main suspect, most frequent first (NO_DATA last). */
    fun summary(events: List<StutterEvent>, seconds: List<SecondSample>, primeMaxMhz: Double?, perfMaxMhz: Double?): List<Pair<Culprit, Int>> =
        events.groupingBy { classify(it, seconds, primeMaxMhz, perfMaxMhz).main }.eachCount().toList()
            .sortedWith(compareBy<Pair<Culprit, Int>> { it.first == Culprit.NO_DATA }.thenByDescending { it.second })
}
