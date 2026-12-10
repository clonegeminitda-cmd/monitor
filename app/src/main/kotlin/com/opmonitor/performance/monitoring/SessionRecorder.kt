package com.opmonitor.performance.monitoring

import com.opmonitor.performance.analysis.FrameSeries
import com.opmonitor.performance.model.SecondSample

/**
 * Records one foreground app's session: frame timestamps of its layer plus one [SecondSample]
 * per second, built only from data actually measured during that second.
 */
class SessionRecorder(val pkg: String, val label: String, val startNs: Long, val startWallMs: Long) {
    val frames = FrameAccumulator(startNs)
    /** Fallback when no layer gives per-frame timestamps (see [FlipCounter]). */
    val flips = FlipCounter()
    var layer: String? = null
    val layersUsed = LinkedHashSet<String>()
    /** Render sizes seen (each read counts once), the latest one, and when it was last read. */
    val renderSizes = LinkedHashMap<String, Int>()
    var renderSize: RenderSize? = null
    var lastRenderReadNs = 0L
    var renderReadFails = 0
    /** --hwclayers gave nothing on this firmware: read the whole dump instead. */
    var renderFullDump = false
    /** The render size seen most often in this session. */
    val mainRenderSize: String? get() = renderSizes.maxByOrNull { it.value }?.key
    var lastResolveNs = 0L
    var resolveAttempts = 0
    var lastFrameSeenNs = startNs
    var pollFailures = 0
    var pollOk = 0
    /** "FrameTracker" or "FrameTimeline" (which `--latency` history the layer answered with). */
    var frameWindow: String? = null
    val seconds = ArrayList<SecondSample>()
    private var nextSec = 0
    private val metricHistory = ArrayDeque<SysMetrics>()
    private val screenOffAt = HashSet<Int>()
    var pausedSinceNs: Long? = null   // app left the foreground; session kept for a grace period

    val durationS get() = seconds.size

    /** Drops the seconds after the app left the foreground for good (the session ended while away). */
    fun trimPausedTail() {
        val since = pausedSinceNs ?: return
        val first = ((since - startNs + 999_999_999L) / 1_000_000_000L).toInt()
        while (seconds.size > maxOf(first, 0)) seconds.removeAt(seconds.size - 1)
    }

    /**
     * Drops the last [n] recorded seconds: the user's chosen tail (end screen, the moment of
     * reaching for the stop button) is not part of the gameplay being measured.
     */
    fun trimTail(n: Int) {
        repeat(minOf(maxOf(n, 0), seconds.size)) { seconds.removeAt(seconds.size - 1) }
    }

    /** Seconds dropped from the start by [trimHead]: the saved session starts this much later. */
    var headTrimS = 0; private set
    val savedStartWallMs get() = startWallMs + headTrimS * 1000L

    /**
     * Drops the first [n] seconds (the tap that started the run, the app still settling) and
     * renumbers the rest from 0; frames move with them in [frameSeries].
     */
    fun trimHead(n: Int) {
        val k = minOf(maxOf(n, 0), seconds.size)
        if (k == 0) return
        repeat(k) { seconds.removeAt(0) }
        for (i in seconds.indices) seconds[i] = seconds[i].copy(t = seconds[i].t - k)
        headTrimS += k
    }

    /**
     * Frame intervals of the kept seconds (after the trims), timed from the kept start.
     *
     * A long interval (the game froze, or showed a still screen for over a second) is a real
     * frame time and is kept, so AVG = frames / time agrees with the per-second FPS (a frozen
     * second is 0 FPS there too). Until 1.0.9 intervals over 1 s were dropped as "paused", which
     * left frozen time out of AVG and made it read higher than the FPS of the seconds. Intervals
     * that touch a second without frame timestamps (screen off, game left, data lost, estimated)
     * are dropped: nothing is known about that time.
     */
    fun frameSeries(): FrameSeries {
        val all = frames.toFrameSeries(pauseMs = 600_000.0)
        val from = headTrimS * 1000
        val limit = from + seconds.size * 1000
        val ft = ArrayList<Float>(all.size); val end = ArrayList<Int>(all.size)
        for (i in 0 until all.size) {
            val e = all.endMs[i] - from
            val st = e - all.frameTimeMs[i]
            if (e < 0 || all.endMs[i] >= limit || st < 0) continue
            val s0 = (st / 1000).toInt(); val s1 = minOf((e - 1).coerceAtLeast(0) / 1000, seconds.size - 1)
            var ok = true
            for (k in s0..s1) {
                val sec = seconds.getOrNull(k)
                if (sec?.fps == null || sec.flags and SecondSample.FLAG_FPS_ESTIMATED != 0) { ok = false; break }
            }
            if (!ok) continue
            ft += all.frameTimeMs[i]; end += e
        }
        return FrameSeries(ft.toFloatArray(), end.toIntArray())
    }

    fun addMetrics(m: SysMetrics) {
        metricHistory.addLast(m)
        while (metricHistory.size > 20) metricHistory.removeFirst()
    }

    fun markScreenOff(nowNs: Long) { screenOffAt += ((nowNs - startNs) / 1_000_000_000L).toInt() }

    private fun metricsAt(endNs: Long): SysMetrics? =
        metricHistory.lastOrNull { it.tNs <= endNs + 300_000_000L && it.tNs >= endNs - 2_500_000_000L }

    /**
     * Emits every second whose window has closed. A second waits up to 2.5 s for frame data
     * (polls are periodic); after that it is written with fps = null (missing), never 0.
     * [flush] (session end) writes every closed second at once without waiting, and never a
     * second that had not ended yet.
     */
    fun finalizeSeconds(nowNs: Long, flush: Boolean = false) {
        while (true) {
            val bStart = startNs + nextSec * 1_000_000_000L
            val bEnd = bStart + 1_000_000_000L
            if (nowNs < bEnd + if (flush) 0L else 150_000_000L) return
            val covered = frames.isCovered(bStart, bEnd)
            if (!flush && !covered && nowNs < bEnd + 2_500_000_000L && pausedSinceNs == null) return
            val screenOff = nextSec in screenOffAt
            val paused = pausedSinceNs?.let { bStart >= it } ?: false
            val usable = !screenOff && !paused
            val flipFrames = if (!covered && usable) flips.framesIn(bStart, bEnd) else null
            val fps = when {
                covered && usable -> frames.framesIn(bStart, bEnd).toDouble()
                flipFrames != null -> Math.round(flipFrames * 10) / 10.0
                else -> null
            }
            val ft = when {
                fps == null -> null
                covered -> frames.avgFrameTimeIn(bStart, bEnd)
                fps > 0 -> 1000.0 / fps
                else -> null
            }
            var flags = 0
            if (!covered && flipFrames == null) flags = flags or SecondSample.FLAG_FPS_SOURCE_LOST
            if (!covered && flipFrames != null) flags = flags or SecondSample.FLAG_FPS_ESTIMATED
            if (screenOff) flags = flags or SecondSample.FLAG_SCREEN_OFF
            val m = metricsAt(bEnd)
            seconds += SecondSample(
                t = nextSec, fps = fps, frameTimeAvgMs = ft,
                cpuTotal = m?.cpuTotal, cpuCores = m?.cpuCores, cpuPrime = m?.cpuPrime, cpuPerf = m?.cpuPerf,
                gpu = m?.gpu, gpuMhz = m?.gpuMhz,
                tempBattery = m?.tempBattery, tempCpu = m?.tempCpu, tempGpu = m?.tempGpu, tempSkin = m?.tempSkin,
                powerW = m?.powerW, ramUsedMb = m?.ramUsedMb, batteryPct = m?.batteryPct, charging = m?.charging,
                thermalStatus = m?.thermalStatus, flags = flags,
                freqPrimeMhz = m?.freqPrimeMhz, freqPerfMhz = m?.freqPerfMhz, capPrimeMhz = m?.capPrimeMhz,
                threadPct = m?.threadPct, threadName = m?.threadName, gameCpuPct = m?.gameCpuPct,
                psiCpuMs = m?.psiCpuMs, psiMemMs = m?.psiMemMs, psiIoMs = m?.psiIoMs,
                gpuLoadPct = m?.gpuLoadPct, gpuGamePct = m?.gpuGamePct,
                cpuLoadPct = m?.cpuLoadPct, cpuLoadPrime = m?.cpuLoadPrime, cpuLoadPerf = m?.cpuLoadPerf,
                gpuCapMhz = m?.gpuCapMhz,
            )
            nextSec++
        }
    }
}
