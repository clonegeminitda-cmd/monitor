package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.27: GPU, thermal and battery sources of non-Adreno phones (Mali, MediaTek GED, Exynos, Tensor). */
class OtherChipsTest {
    @Test fun busyFormats() {
        assertEquals(37.0, GpuParsers.busy("percent", "37\n")!!, 1e-9)            // Mali utilization
        assertEquals(37.0, GpuParsers.busy("percent", "37%")!!, 1e-9)
        assertEquals(42.0, GpuParsers.busy("first", "42 3 55\n")!!, 1e-9)         // MediaTek GED: loading block idle
        assertNull(GpuParsers.busy("first", "Permission denied"))
        assertNull(GpuParsers.busy("first", "250 0 0"))
        assertEquals(50.0, GpuParsers.busy("gpubusy", "500 1000")!!, 1e-9)        // kgsl unchanged
    }

    @Test fun clockUnitsAndMediatekIndex() {
        assertEquals(850.0, GpuParsers.clockMhz("850000000")!!, 1e-9)             // Hz
        assertEquals(848.0, GpuParsers.clockMhz("848000")!!, 1e-9)                // kHz (Mali cur_freq on some kernels)
        assertEquals(545.0, GpuParsers.clockMhz("545")!!, 1e-9)                   // MHz (Exynos)
        assertEquals(484.0, GpuParsers.clockMhz("12 484000\n")!!, 1e-9)           // MediaTek: "opp_index kHz"
        assertNull(GpuParsers.clockMhz("cat: Permission denied"))
    }

    @Test fun onlyKnownOrPatternCheckedPathsAreEverRead() {
        val g = PrivilegedShell.GpuNodes
        assertTrue(g.allowed("/sys/class/misc/mali0/device/utilization"))
        assertTrue(g.allowed("/sys/kernel/ged/hal/gpu_utilization"))
        assertTrue(g.allowed("/sys/devices/platform/1c500000.mali/utilization"))      // Pixel (Tensor)
        assertTrue(g.allowed("/sys/devices/platform/soc/13000000.mali/cur_freq"))     // MediaTek
        assertFalse(g.allowed("/sys/devices/platform/1c500000.mali/../../../data/x"))
        assertFalse(g.allowed("/sys/devices/platform/x.mali/utilization; rm -rf /"))
        assertFalse(g.allowed("/sys/devices/platform/1c500000.mali/power_policy"))
        // the tick script only reads a node that passed the check
        assertFalse(PrivilegedShell.tick(null, false, "/sys/devices/platform/a.mali/x'; reboot", null, false).contains("reboot"))
        assertTrue(PrivilegedShell.tick(null, false, "/sys/devices/platform/1c500000.mali/utilization", null, false).contains("1c500000.mali/utilization"))
        assertTrue(PerfettoGpuFreq.isGpuDevfreq("1c500000.mali"))
    }

    @Test fun thermalZonesFillWhatTheHalLacks() {
        val z = ThermalZones.parse("""
            cpu-0-0-usr 45300
            mtktscpu 51000
            BIG 48000
            gpuss-0 47100
            G3D 46000
            mtktsAP 38000
            battery 331
            modem-lte 39000
            broken -274000
            no-value
        """.trimIndent())
        assertEquals(51.0, z.maxOfType(ThermalSnapshot.TYPE_CPU)!!, 1e-9)
        assertEquals(47.1, z.maxOfType(ThermalSnapshot.TYPE_GPU)!!, 1e-9)
        assertEquals(38.0, z.maxOfType(ThermalSnapshot.TYPE_SKIN)!!, 1e-9)
        assertEquals(33.1, z.maxOfType(ThermalSnapshot.TYPE_BATTERY)!!, 1e-9)   // deci-degrees
        assertEquals(7, z.temps.size)                                           // modem, broken and incomplete lines are dropped
        assertNull(ThermalZones.typeOf("modem-lte"))
    }

    @Test fun thermalZonesAreOnlyReadWhenNeeded() {
        assertFalse(PrivilegedShell.tick(null, false, null, null, thermal = true).contains("@@TZONES"))
        assertTrue(PrivilegedShell.tick(null, false, null, null, thermal = true, thermalZones = true).contains("@@TZONES"))
        assertFalse(PrivilegedShell.tick(null, false, null, null, thermal = false, thermalZones = true).contains("@@TZONES"))
    }

    @Test fun gpuFamilyNames() {
        assertEquals("Adreno", gpuFamily("/sys/class/kgsl/kgsl-3d0/gpubusy"))
        assertEquals("Mali", gpuFamily("/sys/class/misc/mali0/device/utilization"))
        assertEquals("MediaTek GED", gpuFamily("/sys/kernel/ged/hal/gpu_utilization"))
    }
}

/** 1.0.28: per-session smoothness target and dual-cell detection by model. */
class SmoothTargetAndDualCellTest {
    @Test fun targetIsAverageOfFasterHalfOfFirstMinute() {
        // 10 s at 60, 10 s at 40: faster half = the ten 60s
        assertEquals(60, com.opmonitor.performance.analysis.SmoothTarget.ofFps(List(10) { 60.0 } + List(10) { 40.0 }))
        // odd count rounds the half up: 5 values -> top 3 = 120, 110, 100 -> 110 -> nearest step 120
        assertEquals(120, com.opmonitor.performance.analysis.SmoothTarget.ofFps(listOf(120.0, 100.0, 90.0, 110.0, 80.0)))
        assertNull(com.opmonitor.performance.analysis.SmoothTarget.ofFps(listOf(60.0, 60.0, 60.0)))
        assertNull(com.opmonitor.performance.analysis.SmoothTarget.ofFps(emptyList()))
    }

    @Test fun onlyTheFirstMinuteCounts() {
        val secs = List(60) { 50.0 } + List(120) { 120.0 }
        assertEquals(45, com.opmonitor.performance.analysis.SmoothTarget.ofFps(secs.take(com.opmonitor.performance.analysis.SmoothTarget.WINDOW_S)))
    }

    @Test fun batteryUsedPerSession() {
        fun sec(t: Int, pct: Double?, chg: Boolean = false) = com.opmonitor.performance.model.SecondSample(t, 60.0, null, null, null, null, null, null, null, null, null, null, null, 4.0, null, pct, chg, null)
        val used = listOf(sec(0, 80.0), sec(1, null), sec(2, 79.0), sec(3, 75.0))
        assertEquals(5.0, com.opmonitor.performance.analysis.batteryDrop(used)!!, 1e-9)
        assertEquals(5.0, com.opmonitor.performance.analysis.EnergyAnalyzer.summarize(used).batteryDropPct!!, 1e-9)
        assertEquals("5%", com.opmonitor.performance.analysis.batteryDropText(5.0))
        assertEquals("+3%", com.opmonitor.performance.analysis.batteryDropText(com.opmonitor.performance.analysis.batteryDrop(listOf(sec(0, 50.0, true), sec(1, 53.0, true)))))
        assertEquals("—", com.opmonitor.performance.analysis.batteryDropText(com.opmonitor.performance.analysis.batteryDrop(listOf(sec(0, 50.0)))))
    }

    @Test fun targetSnapsToTheNearestCommonStep() {
        val t = com.opmonitor.performance.analysis.SmoothTarget
        assertEquals(30, t.snap(12.0)); assertEquals(30, t.snap(37.0)); assertEquals(45, t.snap(38.0))
        assertEquals(60, t.snap(58.6)); assertEquals(90, t.snap(84.0)); assertEquals(120, t.snap(117.0))
        assertEquals(144, t.snap(140.0)); assertEquals(165, t.snap(170.0)); assertEquals(185, t.snap(240.0))
        assertEquals(60, t.snap(52.5)) // a tie goes to the higher step
        // values stored by 1.0.28–1.0.30 are snapped when read
        assertEquals(120, t.forSession(org.json.JSONObject().put("smoothTarget", 113), emptyList()))
    }

    @Test fun dualCellByModel() {
        val m = DualCellProfile.detect("OnePlus", "CPH2653")!!
        assertEquals(2.0, m.factor, 1e-9)
        assertNull(DualCellProfile.detect("Google", "Pixel 9"))
        val model = DualCellBatteryModel(null).apply { device = m }
        assertEquals(2.0, model.calibration().factor, 1e-9)               // no evidence yet: the known model decides
        model.override = 1.0
        assertEquals(1.0, model.calibration().factor, 1e-9)               // the user's choice still wins
    }

    @Test fun unknownCapacitySkipsTheCapacityTest() {
        val model = DualCellBatteryModel(null)
        for (i in 0 until 20) model.add(DualCellBatteryModel.Sample(i * 1_000_000_000L, -900_000, 3900, 3_000_000, 100.0, false))
        assertEquals(DualCellBatteryModel.Domain.UNKNOWN, model.calibration().domain)
        assertEquals(1.0, model.calibration().factor, 1e-9)
    }
}
