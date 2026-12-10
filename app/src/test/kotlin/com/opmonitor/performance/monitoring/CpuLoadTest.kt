package com.opmonitor.performance.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CPU "% sức thực" = busy × clock / hardware max clock, cores weighted by their max clock. */
class CpuLoadTest {
    // OnePlus 13 (Snapdragon 8 Elite): cpu0-5 up to 3.53 GHz, cpu6-7 (prime) up to 4.32 GHz
    private val perf = CpuCluster(0, (0..5).toList(), 3_532_800L)
    private val prime = CpuCluster(6, listOf(6, 7), 4_320_000L)
    private val clusters = listOf(perf, prime)

    @Test fun fullBusyAtMaxClockIs100() {
        val cores = DoubleArray(8) { 100.0 }
        val r = CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 3532.8, 3532.8), ClusterClock(6, 4320.0, 4320.0)))
        assertEquals(100.0, r.chip!!, 1e-6); assertEquals(100.0, r.prime!!, 1e-6); assertEquals(100.0, r.perf!!, 1e-6)
    }

    @Test fun busyAtHalfClockIsHalf() {
        // the user's example: busy all the time but at half clock = half the work per second
        val cores = DoubleArray(8) { 100.0 }
        val r = CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 1766.4, null), ClusterClock(6, 2160.0, null)))
        assertEquals(50.0, r.chip!!, 1e-6)
    }

    @Test fun clustersWeightedByMaxClock() {
        // only the two prime cores busy at full clock, others idle
        val cores = DoubleArray(8) { if (it >= 6) 100.0 else 0.0 }
        val r = CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 3532.8, null), ClusterClock(6, 4320.0, null)))
        val expected = 2 * 4320.0 / (2 * 4320.0 + 6 * 3532.8) * 100
        assertEquals(expected, r.chip!!, 1e-6) // ~29 %, more than 2/8 = 25 % because prime cores are faster
        assertEquals(100.0, r.prime!!, 1e-6); assertEquals(0.0, r.perf!!, 1e-6)
    }

    @Test fun gameModeCeilingCountsAsUnusedCapacity() {
        // busy 90 % with the clock held at 2.4 GHz of 4.32: 50 % of the prime cluster's capacity
        val cores = DoubleArray(8) { 90.0 }
        val r = CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 3532.8, null), ClusterClock(6, 2400.0, 2400.0)))
        assertEquals(90.0 * 2400.0 / 4320.0, r.prime!!, 1e-6)
    }

    @Test fun offlineCoreIsIdleCapacity() {
        val cores = DoubleArray(8) { 100.0 }.also { it[7] = Double.NaN }
        val r = CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 3532.8, null), ClusterClock(6, 4320.0, null)))
        assertEquals(50.0, r.prime!!, 1e-6)
    }

    @Test fun missingClockGivesNoValue() {
        val cores = DoubleArray(8) { 50.0 }
        assertNull(CpuLoadCalc.compute(cores, clusters, prime, listOf(ClusterClock(0, 3000.0, null))).chip)
        assertNull(CpuLoadCalc.compute(null, clusters, prime, emptyList()).chip)
        assertNull(CpuLoadCalc.compute(cores, listOf(CpuCluster(0, (0..7).toList(), null)), null, listOf(ClusterClock(0, 3000.0, null))).chip)
    }

    // --- 1.0.17: busy-weighted clock over ~250 ms steps (Chuyên sâu) ---

    /** /proc/stat with per-core (busy, idle) jiffies. */
    private fun stat(vararg busyIdle: Pair<Long, Long>) = ProcStat.parse(
        "cpu 0 0 0 0\n" + busyIdle.mapIndexed { i, (b, idle) -> "cpu$i $b 0 0 $idle 0 0 0 0" }.joinToString("\n"))
    private fun tis(vararg kv: Pair<Long, Long>) = mapOf(*kv)

    @Test fun busyAtHighClockIsNotAveragedDown() {
        // one cluster of one core, max 4320 MHz. Step 1: flat out at 4320 MHz; step 2: idle at 1000 MHz.
        val one = CpuCluster(0, listOf(0), 4_320_000L)
        val s = CpuLoadSampler()
        s.add(stat(0L to 0L), mapOf(0 to tis(4_320_000L to 0L, 1_000_000L to 0L)), listOf(one))
        s.add(stat(25L to 0L), mapOf(0 to tis(4_320_000L to 25L, 1_000_000L to 0L)), listOf(one))
        s.add(stat(25L to 25L), mapOf(0 to tis(4_320_000L to 25L, 1_000_000L to 25L)), listOf(one))
        val p = s.take()
        assertEquals(2, p.steps)
        assertEquals(4320.0, p.coreMhz[0]!!, 1e-9)
        val cores = doubleArrayOf(50.0)
        val avgClock = (4320.0 + 1000.0) / 2 // what time_in_state over the whole period says
        val old = CpuLoadCalc.compute(cores, listOf(one), null, listOf(ClusterClock(0, avgClock, null)))
        val new = CpuLoadCalc.compute(cores, listOf(one), null, listOf(ClusterClock(0, avgClock, null)), p.coreMhz)
        assertEquals(50.0 * avgClock / 4320.0, old.chip!!, 1e-9) // ~31 %: the idle half dragged the clock down
        assertEquals(50.0, new.chip!!, 1e-9)                       // half the time at full clock = half the capacity
        assertEquals(0, s.take().steps) // the next period starts empty
    }

    @Test fun oneStepEqualsTheTimeAverage() {
        val one = CpuCluster(0, listOf(0), 4_000_000L)
        val s = CpuLoadSampler()
        s.add(stat(0L to 0L), mapOf(0 to tis(4_000_000L to 0L, 2_000_000L to 0L)), listOf(one))
        s.add(stat(30L to 70L), mapOf(0 to tis(4_000_000L to 50L, 2_000_000L to 50L)), listOf(one))
        val p = s.take()
        assertEquals(1, p.steps)
        assertEquals(3000.0, p.coreMhz[0]!!, 1e-9)
    }

    @Test fun withoutTimeInStateTheClusterClockIsUsed() {
        val s = CpuLoadSampler()
        s.add(stat(*Array(8) { 0L to 0L }), emptyMap(), clusters)
        s.add(stat(*Array(8) { 10L to 15L }), emptyMap(), clusters)
        s.add(stat(*Array(8) { 20L to 30L }), emptyMap(), clusters)
        val p = s.take()
        assertEquals(2, p.steps)
        assertTrue(p.coreMhz.isEmpty())
        // an empty map changes nothing: same as the old formula
        val cores = DoubleArray(8) { 40.0 }
        val clk = listOf(ClusterClock(0, 2000.0, null), ClusterClock(6, 3000.0, null))
        assertEquals(CpuLoadCalc.compute(cores, clusters, prime, clk).chip!!, CpuLoadCalc.compute(cores, clusters, prime, clk, p.coreMhz).chip!!, 1e-12)
    }

    @Test fun lightReadIsOnlySentWhenAsked() {
        val lite = com.opmonitor.performance.adb.PrivilegedShell.tick(null, false, null, null, false, cpuLite = true)
        assertTrue(lite.contains("@@LSTAT") && lite.contains("stats/time_in_state") && !lite.contains("@@STAT;"))
        val full = com.opmonitor.performance.adb.PrivilegedShell.tick(null, true, null, null, false, cpuLite = true)
        assertTrue(full.contains("@@STAT;") && !full.contains("@@LSTAT")) // the system read already has both
        assertTrue(!com.opmonitor.performance.adb.PrivilegedShell.tick(null, false, null, null, false).contains("@@LSTAT"))
        // the light read parses like the full one
        val st = ProcStat.parse("cpu0 1 2 3 4 5 6 7 8\ncpu1 1 1 1 1 1 1 1 1")!!
        assertEquals(2, st.cores.size)
        val f = CpuFreqDump.parse("P policy0\n300000 5\n4320000 7\nP policy6\n1000000 3")
        assertEquals(mapOf(300_000L to 5L, 4_320_000L to 7L), f.timeInState[0])
        assertEquals(mapOf(1_000_000L to 3L), f.timeInState[6])
    }

    @Test fun methodCounterSummary() {
        val m = LoadMethodCounter()
        assertEquals("", m.cpu())
        m.cpuDense = 9; m.cpuCoarse = 1; m.gpuWall = 3
        assertEquals("dense 90%", m.cpu()); assertEquals("time 100%", m.gpu())
        m.reset(); assertEquals("", m.gpu())
    }
}
