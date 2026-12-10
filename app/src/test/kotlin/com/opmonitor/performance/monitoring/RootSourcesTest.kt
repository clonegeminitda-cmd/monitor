package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import com.opmonitor.performance.adb.RootShell
import com.opmonitor.performance.analysis.FrameSeries
import com.opmonitor.performance.analysis.LockDetector
import com.opmonitor.performance.analysis.LockKind
import com.opmonitor.performance.model.SecondSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.33: sources opened by root, with numbers read from the user's OnePlus 13 (KernelSU). */
class RootSourcesTest {
    private val tableText = "1100 1050 967 900 832 734 660 607 525 443 389 342 222 160 "
    private val read1 = "612098 170387 131996 84672 170671 105083 193285 340957 686348 1705008 10197484 23588712 116880348 157722109 "
    private val read2 = "612098 170387 131996 84672 170671 105083 193285 340957 686348 1705008 10197484 23588712 117106425 157722109 "

    @Test fun clockTableInMhzOrHz() {
        assertEquals(14, KgslClockStats.table(tableText)!!.size)
        assertEquals(1100.0, KgslClockStats.table("1100000000 1050000000 222000000")!!.first(), 1e-9)
        assertNull(KgslClockStats.table("Permission denied"))
        assertNull(KgslClockStats.counters("cat: gpu_clock_stats: Permission denied"))
    }

    @Test fun busyAndBusyWeightedClockFromTwoReads() {
        val t = KgslClockStats.Tracker(KgslClockStats.table(tableText)!!)
        assertNull(t.update(KgslClockStats.counters(read1)!!, 0L, 1100.0))
        // on the phone: only the 222 MHz level moved, by 226 077 µs, in about one second
        val w = t.update(KgslClockStats.counters(read2)!!, 1_000_000_000L, 1100.0)!!
        assertEquals(22.6, w.busyPct!!, 0.1)
        assertEquals(222.0, w.busyMhz!!, 1e-9)
        assertEquals(22.6 * 222 / 1100, w.loadPct!!, 0.05)
        // idle second: no busy time at all
        val idle = t.update(KgslClockStats.counters(read2)!!, 2_000_000_000L, 1100.0)!!
        assertEquals(0.0, idle.busyPct!!, 1e-9); assertNull(idle.busyMhz); assertEquals(0.0, idle.loadPct!!, 1e-9)
        // counters going backwards (GPU restarted): skipped, next read starts again
        assertNull(t.update(KgslClockStats.counters(read1)!!, 3_000_000_000L, 1100.0))
    }

    @Test fun mixedLevelsWeightTheClockByBusyTime() {
        val t = KgslClockStats.Tracker(listOf(1100.0, 550.0))
        t.update(listOf(0L, 0L), 0L, 1100.0)
        val w = t.update(listOf(300_000L, 300_000L), 1_000_000_000L, 1100.0)!!
        assertEquals(60.0, w.busyPct!!, 1e-9); assertEquals(825.0, w.busyMhz!!, 1e-9); assertEquals(45.0, w.loadPct!!, 1e-9)
    }

    @Test fun rootWrapCarriesTheScriptIntact() {
        val script = PrivilegedShell.tick("SurfaceView[com.a/b](BLAST)#3", cpu = true, gpuBusy = "/sys/class/kgsl/kgsl-3d0/gpubusy",
            gpuClock = null, thermal = true, gpuClockStats = true)
        val w = RootShell.wrap(script)
        val b64 = Regex("echo '([A-Za-z0-9+/=]+)'").find(w)!!.groupValues[1]
        assertEquals(java.util.Base64.getEncoder().encodeToString(script.toByteArray()), b64)
        assertEquals(script, String(java.util.Base64.getDecoder().decode(b64)))
        assertTrue(w.startsWith("su -c \"\$(echo '") && w.endsWith("' | base64 -d)\" 2>&1"))
        assertTrue(script.contains("@@GPUCS") && script.contains("thermal_pwrlevel"))
        for (n in 0..5) assertEquals(java.util.Base64.getEncoder().encodeToString(ByteArray(n) { (it * 77).toByte() }), RootShell.b64(ByteArray(n) { (it * 77).toByte() }))
        assertTrue(RootShell.isRoot("uid=0(root) gid=0(root) groups=0(root) context=u:r:ksu:s0"))
    }

    @Test fun gpuThermalCeilingMarksAHeatCap() {
        val ft = ArrayList<Float>(); val end = ArrayList<Int>(); var t = 0.0
        val plan = List(60) { 120 } + List(40) { 60 }
        for (fps in plan) repeat(fps) { val x = 1000f / fps; t += x; ft += x; end += kotlin.math.floor(t - 0.001).toInt() }
        val frames = FrameSeries(ft.toFloatArray(), end.toIntArray())
        fun secs(cap: (Int) -> Double?) = plan.indices.map { SecondSample(it, plan[it].toDouble(), null, null, null, null, null, null, null, 40.0, null, null, null, null, null, null, false, 0, gpuCapMhz = cap(it)) }
        assertEquals(LockKind.GAME, LockDetector.detect(frames, secs { 1100.0 }).single().kind)
        assertEquals(LockKind.THERMAL, LockDetector.detect(frames, secs { if (it >= 58) 734.0 else 1100.0 }).single().kind)
    }
}
