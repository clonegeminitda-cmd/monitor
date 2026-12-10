package com.opmonitor.performance.benchmark

import com.opmonitor.performance.monitoring.ClusterClock
import com.opmonitor.performance.monitoring.CpuCluster
import com.opmonitor.performance.monitoring.CpuFreqPoint
import com.opmonitor.performance.monitoring.CpuLoadCalc
import com.opmonitor.performance.monitoring.PerfettoGpuFreq
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** The 1-minute benchmark's maths (1.0.22): curve fit, cluster weights, stored calibration, and its use in "% sức thực". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE)
class BenchmarkTest {
    private val S = 1_000_000_000L
    private val perf = CpuCluster(0, (0..5).toList(), 3_532_800L)
    private val prime = CpuCluster(6, listOf(6, 7), 4_320_000L)
    private val clusters = listOf(perf, prime)

    /** A log of 2 ms bursts on cpu 7 whose throughput follows clock^alpha, at the clocks in [steps] (one second each). */
    private fun logFor(steps: List<Double>, alpha: Double, perSecond: Int = 100): Pair<BurstLog, List<CpuFreqPoint>> {
        val l = BurstLog(); val pts = ArrayList<CpuFreqPoint>()
        steps.forEachIndexed { k, mhz ->
            pts += CpuFreqPoint(k * S, 6, mhz)
            for (i in 0 until perSecond) {
                val s = k * S + i * 10_000_000L + 1_000_000L
                l.add(s, s + 2_000_000L, (Math.pow(mhz, alpha) * 2).toInt(), 7)
            }
        }
        return l to pts
    }

    @Test fun curveRecoversExponent() {
        val (l, pts) = logFor(listOf(1000.0, 1500.0, 2200.0, 3000.0, 3800.0, 4320.0), 0.8)
        val c = BenchMath.curve(listOf(l), prime, BenchMath.clusterClocks(pts, clusters)[6])
        assertTrue(c.why, c.usable)
        assertEquals(0.8, c.alpha!!, 0.02)
        assertEquals(6, c.points.size)
    }

    @Test fun curveRefusedWhenClockRangeIsNarrow() {
        val (l, pts) = logFor(listOf(3800.0, 4000.0, 4150.0, 4320.0), 0.8)
        val c = BenchMath.curve(listOf(l), prime, BenchMath.clusterClocks(pts, clusters)[6])
        assertFalse(c.usable); assertNull(c.alpha)
    }

    @Test fun curveRefusedWithoutClockEventsOrWithTooFewLevels() {
        val (l, pts) = logFor(listOf(2000.0, 4320.0), 0.8)
        assertFalse(BenchMath.curve(listOf(l), prime, null).usable)
        assertFalse(BenchMath.curve(listOf(l), prime, BenchMath.clusterClocks(pts, clusters)[6]).usable)
        // bursts on another cluster are ignored
        assertTrue(BenchMath.curve(listOf(l), perf, BenchMath.clusterClocks(pts, clusters)[6]).points.isEmpty())
    }

    @Test fun curveRefusedWhenSuperLinear() {
        // short bursts at low clocks look slower than they are (cold caches): exponent far above 1 is not believed
        val (l, pts) = logFor(listOf(1000.0, 1500.0, 2200.0, 3000.0, 3800.0, 4320.0), 1.6)
        assertFalse(BenchMath.curve(listOf(l), prime, BenchMath.clusterClocks(pts, clusters)[6]).usable)
    }

    @Test fun throughputAndMainCore() {
        val l = BurstLog()
        for (i in 0 until 100) l.add(i * 10_000_000L, i * 10_000_000L + 9_000_000L, 50, if (i < 70) 7 else 3)
        val (ops, cpu) = BenchMath.throughput(l, 0, S)!!
        assertEquals(5000.0, ops, 1e-6); assertEquals(7, cpu)
        assertNull(BenchMath.throughput(l, 2 * S, 3 * S))
    }

    @Test fun weightsScaleToMaxClockAndNeedEveryCluster() {
        val threads = (0..5).map { 900.0 to it } + listOf(1500.0 to 6, 1520.0 to 7)
        // perf cluster ran at 90 % of its max clock during the phase, prime at max
        val w = BenchMath.weights(threads, clusters, mapOf(0 to 3532.8 * 0.9, 6 to 4320.0), 1.0)!!
        assertEquals(1000.0, w[0]!!, 1e-6); assertEquals(1510.0, w[6]!!, 1e-6)
        assertTrue(BenchMath.weightsSane(w, clusters))
        assertNull(BenchMath.weights(threads.filter { it.second < 6 }, clusters, mapOf(0 to 3000.0, 6 to 4320.0), 1.0))
        assertFalse(BenchMath.weightsSane(mapOf(0 to 100.0, 6 to 1500.0), clusters))
    }

    @Test fun calibrationParsesOnlyWhatIsUsable() {
        assertNull(Calibration.parse(""))
        assertNull(Calibration.parse("not json"))
        val c = Calibration.parse("""{"when":5,"alpha":0.82,"alphaUsable":true,"weights":{"0":1000.0,"6":1500.0},"gpuMaxMhz":1100.0}""")!!
        assertEquals(0.82, c.alpha!!, 1e-9); assertEquals(1500.0, c.weights!![6]!!, 1e-9); assertEquals(1100.0, c.gpuMaxMhz!!, 1e-9)
        val d = Calibration.parse("""{"when":5,"alpha":0.4,"alphaUsable":false}""")!!
        assertNull(d.alpha); assertNull(d.weights); assertNull(d.gpuMaxMhz)
    }

    @Test fun resultRoundTripsThroughJson() {
        val (l, pts) = logFor(listOf(1000.0, 1500.0, 2200.0, 3000.0, 3800.0, 4320.0), 0.8)
        val curve = BenchMath.curve(listOf(l), prime, BenchMath.clusterClocks(pts, clusters)[6])
        val r = BenchResult(1_700_000_000_000L, 1500.0, 7, 8400.0, mapOf(0 to 900.0, 6 to 1500.0), 0.93, curve, 6, mapOf(0 to 1000.0, 6 to 1510.0),
            mapOf(6 to 4320.0), mapOf(0 to 3179.5, 6 to 4320.0), 41.5, 1100.0, 1050.0, null, 0, 1, listOf("ghi chú"), emptyMap())
        val c = Calibration.parse(r.toJson())!!
        assertEquals(0.8, c.alpha!!, 0.02); assertEquals(1100.0, c.gpuMaxMhz!!, 1e-9); assertEquals(1510.0, c.weights!![6]!!, 1e-9)
        assertTrue(r.summary().contains("xung GPU")); assertTrue(r.summary().lines().size <= 5); assertFalse(r.summary().contains("ghi chú"))
        assertTrue(r.details().contains("ghi chú"))
        assertEquals(r.summary(), BenchResult.shortFromJson(r.toJson()))
    }

    @Test fun workerLogsBurstsAndStopsOnTime() {
        val w = Worker({ System.nanoTime() }, { 3 })
        val t0 = System.nanoTime()
        w.run(t0 + 120_000_000L, 2_000_000L, 2_000_000L)
        val took = System.nanoTime() - t0
        assertTrue("took $took", took in 110_000_000L..600_000_000L)
        assertTrue(w.log.n >= 5)
        for (i in 0 until w.log.n) { assertTrue(w.log.ops[i] >= 1); assertTrue(w.log.end[i] > w.log.start[i]); assertEquals(3, w.log.cpu[i]) }
        assertNotNull(BenchMath.throughput(w.log, t0, t0 + took))
    }

    // --- use in "% sức thực" ---
    @Test fun alphaRaisesLoadAtLowClockOnly() {
        val cores = DoubleArray(8) { 100.0 }
        val half = listOf(ClusterClock(0, 1766.4, null), ClusterClock(6, 2160.0, null))
        val full = listOf(ClusterClock(0, 3532.8, null), ClusterClock(6, 4320.0, null))
        assertEquals(50.0, CpuLoadCalc.compute(cores, clusters, prime, half).chip!!, 1e-6)
        assertEquals(Math.pow(0.5, 0.8) * 100, CpuLoadCalc.compute(cores, clusters, prime, half, null, 0.8, null).chip!!, 1e-6)
        assertEquals(100.0, CpuLoadCalc.compute(cores, clusters, prime, full, null, 0.8, null).chip!!, 1e-6)
    }

    @Test fun measuredWeightsReplaceMaxClock() {
        val cores = DoubleArray(8) { if (it >= 6) 100.0 else 0.0 }
        val full = listOf(ClusterClock(0, 3532.8, null), ClusterClock(6, 4320.0, null))
        val r = CpuLoadCalc.compute(cores, clusters, prime, full, null, null, mapOf(0 to 1000.0, 6 to 2000.0))
        assertEquals(2 * 2000.0 / (6 * 1000.0 + 2 * 2000.0) * 100, r.chip!!, 1e-6)
        // a weight missing for one cluster: fall back to max clock for all
        val old = CpuLoadCalc.compute(cores, clusters, prime, full).chip!!
        assertEquals(old, CpuLoadCalc.compute(cores, clusters, prime, full, null, null, mapOf(6 to 2000.0)).chip!!, 1e-6)
    }

    // --- cpu_frequency in the trace ---
    private fun varint(v0: Long) = ByteArrayOutputStream().apply { var v = v0; while (true) { if (v and 0x7FL.inv() == 0L) { write(v.toInt()); break }; write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 } }.toByteArray()
    private fun vf(f: Int, v: Long) = varint((f.toLong() shl 3) or 0) + varint(v)
    private fun lf(f: Int, b: ByteArray) = varint((f.toLong() shl 3) or 2) + varint(b.size.toLong()) + b

    @Test fun decodesCpuFrequencyEvents() {
        val bytes = lf(1, lf(1, lf(2, vf(1, 5 * S) + lf(11, vf(1, 4_320_000) + vf(2, 6))))) + lf(1, lf(1, lf(2, vf(1, 6 * S) + lf(11, vf(1, 1_017_600) + vf(2, 0)))))
        val c = PerfettoGpuFreq.decode(bytes)
        assertEquals(listOf(CpuFreqPoint(5 * S, 6, 4320.0), CpuFreqPoint(6 * S, 0, 1017.6)), c.cpuPoints)
        assertTrue(c.points.isEmpty())
        val clocks = BenchMath.clusterClocks(c.cpuPoints, clusters)
        assertEquals(4320.0, clocks[6]!!.avgMhz(5 * S, 7 * S)!!, 1e-6)
    }
}
