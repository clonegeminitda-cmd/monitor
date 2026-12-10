package com.opmonitor.performance.monitoring

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.view.Display

/** Latest system metrics; null = not measured / not available (never 0 as a placeholder). */
data class SysMetrics(
    val tNs: Long,
    val cpuTotal: Double? = null,
    val cpuCores: DoubleArray? = null,
    val cpuPrime: Double? = null,
    val cpuPerf: Double? = null,
    val primeCores: List<Int> = emptyList(),
    val gpu: Double? = null,
    val gpuMhz: Double? = null,
    val tempBattery: Double? = null,
    val tempCpu: Double? = null,
    val tempGpu: Double? = null,
    val tempSkin: Double? = null,
    val powerW: Double? = null,
    val currentMa: Double? = null,
    val voltageV: Double? = null,
    val ramUsedMb: Double? = null,
    val ramTotalMb: Double? = null,
    val batteryPct: Double? = null,
    val charging: Boolean? = null,
    val thermalStatus: Int? = null,
    val refreshHz: Double? = null,
    val freqPrimeMhz: Double? = null,
    val freqPerfMhz: Double? = null,
    val capPrimeMhz: Double? = null,
    val threadPct: Double? = null,
    val threadName: String? = null,
    val gameCpuPct: Double? = null,
    val psiCpuMs: Double? = null,
    val psiMemMs: Double? = null,
    val psiIoMs: Double? = null,
    val gpuLoadPct: Double? = null,
    val gpuGamePct: Double? = null,
    val cpuLoadPct: Double? = null,
    val cpuLoadPrime: Double? = null,
    val cpuLoadPerf: Double? = null,
    /** 1.0.33 (root): GPU clock ceiling set by the thermal framework (kgsl thermal_pwrlevel), MHz. */
    val gpuCapMhz: Double? = null,
    val cpuNote: String? = null,
    val gpuNote: String? = null,
)

/** CPU usage from /proc/stat deltas (read through the shell; apps cannot read it since Android 8). */
class CpuUsageTracker {
    private var prev: ProcStat? = null
    var clusters: List<CpuCluster> = emptyList()
    var prime: CpuCluster? = null

    data class Result(val total: Double?, val cores: DoubleArray?, val prime: Double?, val perf: Double?)

    fun update(text: String): Result? {
        val cur = ProcStat.parse(text) ?: return null
        val p = prev
        prev = cur
        if (p == null) return null
        val total = ProcStat.usage(p.total, cur.total)
        val maxCore = maxOf(cur.cores.keys.maxOrNull() ?: -1, clusters.flatMap { it.cpus }.maxOrNull() ?: -1)
        val cores = DoubleArray(maxCore + 1) { i -> ProcStat.usage(p.cores[i], cur.cores[i]) ?: Double.NaN }
        val pr = prime
        fun avg(cpus: List<Int>): Double? {
            val v = cpus.mapNotNull { c -> cores.getOrNull(c)?.takeIf { !it.isNaN() } }
            return if (v.isEmpty()) null else v.average()
        }
        val primeAvg = pr?.let { avg(it.cpus) }
        val perfAvg = if (pr != null) avg(clusters.filter { it !== pr }.flatMap { it.cpus }) else null
        return Result(total, cores, primeAvg, perfAvg)
    }
}

/** Metrics an ordinary app can read without shell access. */
class AppSideCollectors(private val ctx: Context) {
    private val bm = ctx.getSystemService(BatteryManager::class.java)
    private val am = ctx.getSystemService(ActivityManager::class.java)
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val dm = ctx.getSystemService(DisplayManager::class.java)
    val battery = DualCellBatteryModel().apply {
        // 1.0.28: this phone's own rated capacity and, for confirmed models, its known factor
        device = DualCellProfile.detect(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
        val rated = DualCellProfile.ratedCapacityMah(ctx)
        nominalEquivalentMah = rated ?: if (device != null) 6000.0 else null
    }

    data class Battery(val sample: DualCellBatteryModel.Sample, val tempC: Double?, val pct: Double?, val charging: Boolean,
                       val energyNwh: Long?)

    fun readBattery(nowNs: Long): Battery {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) level * 100.0 / scale else null
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = plugged || status == BatteryManager.BATTERY_STATUS_CHARGING
        val mv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE && it > -400 }?.let { it / 10.0 }
        fun prop(id: Int): Long? = bm.getLongProperty(id).takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() }
        val cur = prop(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val cc = prop(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }
        val energy = prop(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)?.takeIf { it > 0 }
        val s = DualCellBatteryModel.Sample(nowNs, cur, mv, cc, pct, charging)
        battery.add(s)
        return Battery(s, temp, pct, charging, energy)
    }

    fun ram(): Pair<Double, Double> {
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        return (mi.totalMem - mi.availMem) / 1048576.0 to mi.totalMem / 1048576.0
    }

    fun thermalStatus(): Int = pm.currentThermalStatus
    fun interactive(): Boolean = pm.isInteractive
    fun refreshHz(): Double? = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.toDouble()

    fun hasUsageAccess(): Boolean {
        return com.opmonitor.performance.adb.SelfGrant.usageAllowed(ctx)
    }

    private var lastFg: String? = null
    private var lastQueryMs = 0L

    /** Foreground package from usage events (needs usage access, which the app can grant itself via ADB). */
    fun foregroundFromUsageStats(): String? {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val from = if (lastQueryMs == 0L) now - 3_600_000 else lastQueryMs - 2_000
        val ev = usm.queryEvents(from, now)
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) lastFg = e.packageName
        }
        lastQueryMs = now
        return lastFg
    }
}
