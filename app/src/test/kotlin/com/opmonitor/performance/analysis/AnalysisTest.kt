package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.Severity
import com.opmonitor.performance.model.StutterKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {
    private fun sec(t: Int, fps: Double?, power: Double? = null, charging: Boolean? = false, batt: Double? = null) =
        SecondSample(t, fps, null, null, null, null, null, null, null, null, null, null, null, power, null, batt, charging, null)

    private fun series(ft: List<Float>): FrameSeries {
        var t = 0f
        val end = ft.map { t += it; t.toInt() }
        return FrameSeries(ft.toFloatArray(), end.toIntArray())
    }

    @Test fun frameTimeAndFpsFormula() {
        // 1 ms = 1,000,000 ns; FrameTime = Δpresent / 1e6; FPS_i = 1000 / FrameTime
        val ns = longArrayOf(0, 16_666_667, 33_333_334, 50_000_000)
        val fs = FrameSeries.fromPresentTimes(ns, 0)
        assertEquals(3, fs.size)
        assertEquals(16.6667, fs.frameTimeMs[0].toDouble(), 1e-3)
        assertEquals(60.0, 1000.0 / fs.frameTimeMs[0], 1e-2)
    }

    @Test fun averageFpsIsFramesOverTime() {
        val ft = List(50) { 10f } + List(50) { 30f } // 100 frames in 2000 ms
        val s = FpsStatistics.summarize(series(ft), emptyList(), 60)
        assertEquals(50.0, s.avgFps!!, 1e-9) // NOT the mean of per-frame FPS (which would be 66.7)
    }

    @Test fun percentileType7() {
        val a = floatArrayOf(1f, 2f, 3f, 4f, 5f)
        assertEquals(3.0, Percentile.ofSorted(a, 50.0)!!, 1e-9)
        assertEquals(4.6, Percentile.ofSorted(a, 90.0)!!, 1e-6)
        assertEquals(5.0, Percentile.ofSorted(a, 100.0)!!, 1e-9)
        assertNull(Percentile.ofSorted(FloatArray(0), 50.0))
    }

    @Test fun lowsFromFrameTimePercentiles() {
        // 990 frames of 10 ms + 10 frames of 50 ms (1 %): P99 interpolates inside the slow tail.
        val ft = List(990) { 10f } + List(10) { 50f }
        val s = FpsStatistics.summarize(series(ft.shuffled(java.util.Random(1))), emptyList(), 60)
        val sorted = ft.sorted().toFloatArray()
        assertEquals(1000.0 / Percentile.ofSorted(sorted, 99.0)!!, s.low1Frame!!, 1e-9)
        assertEquals(96.15, s.avgFps!!, 0.01)
        assertEquals(s.avgFps!!, s.low5!!, 1e-9) // P95 = 10 ms is faster than the average pace: shown as AVG
        assertEquals(20.0, s.low01!!, 1e-6)      // P99.9 = 50 ms
        assertEquals(50.0, Percentile.slowestMean(sorted, 1.0)!!, 1e-9) // "TB 1% khung chậm nhất" row
    }

    /** User report (1.0.9): a steady 30 FPS cutscene read 1% Low 16 because of a few camera cuts. */
    @Test fun aFewLongFramesDoNotSinkOnePercentLow() {
        val cutscene = List(5400) { if (it % 2 == 0) 33.3f else 33.4f } + List(10) { 150f } // 3 min at 30 FPS, 10 cuts
        val s = FpsStatistics.summarize(series(cutscene.shuffled(java.util.Random(5))), emptyList(), 30)
        assertTrue("${s.low1Frame}", s.low1Frame!! > 29.5 && s.low1Frame!! <= s.avgFps!!)
        val worst = Percentile.slowestMean(cutscene.sorted().toFloatArray(), 1.0)!!
        assertTrue("$worst", 1000.0 / worst < 20) // the old formula: ~18 FPS
    }

    /** User report (Genshin, 60 FPS cap): 1% Low 60,2 above AVG 59,9 with 1000 / P99. */
    @Test fun onePercentLowNeverAboveAverage() {
        val capped = List(11_600) { 16.6f } + List(20) { 100f }
        val sorted = capped.sorted().toFloatArray()
        assertTrue(1000.0 / Percentile.ofSorted(sorted, 99.0)!! > 1000.0 * capped.size / capped.sum()) // the old formula's bug
        val s = FpsStatistics.summarize(series(capped.shuffled(java.util.Random(3))), emptyList(), 60)
        assertTrue("${s.low1Frame} vs ${s.avgFps}", s.low1Frame!! <= s.avgFps!!)
        val rnd = java.util.Random(7)
        repeat(200) {
            val n = 1000 + rnd.nextInt(5000)
            val base = listOf(8.33f, 11.1f, 16.67f, 33.3f)[rnd.nextInt(4)]
            val ft = List(n) { if (rnd.nextInt(200) == 0) base * (2 + rnd.nextInt(10)) else base + (rnd.nextGaussian() * 0.3).toFloat().coerceAtLeast(-base / 2) }
            val r = FpsStatistics.summarize(series(ft), emptyList(), 60)
            assertTrue(r.low01!! <= r.low1Frame!! + 1e-9 && r.low1Frame!! <= r.low5!! + 1e-9 && r.low5!! <= r.avgFps!! + 1e-9)
        }
    }

    /** User's choice (1.0.12): the 1% Low cell comes from per-second FPS, like Scene. */
    @Test fun onePercentLowPerSecond() {
        // Wuthering Waves report: flat 60 FPS, worst second 54, 1.6 % of frames shown twice (33 ms)
        val secs = (0 until 116).map { SecondSample(it, if (it == 40) 54.0 else if (it == 80) 57.0 else 59.0, null, null, null, null, null, null, null, null, null, null, null, null, null, null, false, 0) }
        val ft = List(6860) { if (it % 61 == 0) 33.3f else 16.67f }
        val s = FpsStatistics.summarize(series(ft), secs, 60)
        assertEquals((54.0 + 57.0) / 2, s.low1!!, 1e-9)          // mean of the lowest 2 of 116 seconds
        assertEquals(30.0, s.low1Frame!!, 0.2)                    // per frame it stays 30, shown in the details
        assertTrue(FpsStatistics.slowFrames(ft.toFloatArray())!!.sharePct in 1.5..1.7)
        assertEquals(30.0, FpsStatistics.lowPerSecond(listOf(30.0, 60.0))!!, 1e-9)
        assertNull(FpsStatistics.lowPerSecond(emptyList()))
    }

    @Test fun lowsNeedEnoughFrames() {
        val s = FpsStatistics.summarize(series(List(50) { 16.7f }), emptyList(), 60)
        assertTrue(s.low5 != null)
        assertNull(s.low1)   // < 100 intervals
        assertNull(s.low01)  // < 1000 intervals
    }

    @Test fun varianceAndStdDevUsePerSecondSeries() {
        val secs = listOf(sec(0, 50.0), sec(1, 60.0), sec(2, 55.0), sec(3, null))
        val s = FpsStatistics.summarize(series(List(30) { 16f }), secs, 45)
        // mean 55, population variance ((25+25+0)/3)
        assertEquals(50.0 / 3, s.varianceFps2!!, 1e-9)
        assertEquals(Math.sqrt(50.0 / 3), s.stdDevFps!!, 1e-9)
        assertEquals(60.0, s.maxFps!!, 0.0)
        assertEquals(50.0, s.minFps!!, 0.0)
        assertEquals(3, s.measuredSeconds); assertEquals(1, s.missingSeconds)
    }

    @Test fun missingSecondsNeverBecomeZero() {
        val secs = listOf(sec(0, null), sec(1, 60.0), sec(2, null))
        val s = FpsStatistics.summarize(series(List(30) { 16f }), secs, 45)
        assertEquals(60.0, s.minFps!!, 0.0)
    }

    @Test fun smoothness() {
        // target 45 -> 22.22 ms (+0.5 ms tolerance). 8 of 10 frames qualify.
        val ft = List(8) { 16.7f } + listOf(30f, 40f)
        val s = FpsStatistics.summarize(series(ft), listOf(sec(0, 50.0), sec(1, 40.0)), 45)
        assertEquals(80.0, s.smoothnessPct!!, 1e-9)
        assertEquals(50.0, s.secondsAtOrAboveTargetPct!!, 1e-9)
    }

    @Test fun pacingStability() {
        assertEquals(100.0, FpsStatistics.pacingStability(FloatArray(40) { 16.7f })!!, 1e-9)
        val alt = FloatArray(40) { if (it % 2 == 0) 8.3f else 25f }
        assertEquals(0.0, FpsStatistics.pacingStability(alt)!!, 1e-9)
    }

    @Test fun pauseIntervalsAndBreaksAreNotFrameTimes() {
        val ns = longArrayOf(0, 16_000_000, 32_000_000, 3_000_000_000, 3_016_000_000, 3_032_000_000)
        val fs = FrameSeries.fromPresentTimes(ns, 0, breaks = setOf(5))
        // intervals: 16, 16, (2968 pause, dropped), 16, (break at 5, dropped)
        assertEquals(3, fs.size)
    }

    @Test fun stutterSpikeDetectionAndSeverity() {
        val ft = MutableList(400) { 16.7f }
        ft[100] = 40f   // 2.4x -> light
        ft[200] = 60f   // >= 50 ms -> medium
        ft[300] = 120f  // >= 100 ms -> severe
        val ev = StutterAnalyzer.analyze(series(ft), emptyList())
        assertEquals(3, ev.size)
        assertEquals(listOf(Severity.LIGHT, Severity.MEDIUM, Severity.SEVERE), ev.map { it.severity })
        assertTrue(ev.all { it.kind == StutterKind.SPIKE })
    }

    @Test fun stutterSpikesWithinMergeWindowCollapse() {
        val ft = MutableList(100) { 16.7f }
        ft[50] = 40f; ft[52] = 70f
        val ev = StutterAnalyzer.analyze(series(ft), emptyList())
        assertEquals(1, ev.size)
        assertEquals(70.0, ev[0].frameTimeMs!!, 1e-3)
    }

    @Test fun sustainedLowFps() {
        val secs = (0 until 30).map { sec(it, if (it in 10..14) 25.0 else 60.0) }
        val ev = StutterAnalyzer.analyze(series(List(30) { 16.7f }), secs).filter { it.kind == StutterKind.SUSTAINED_LOW }
        assertEquals(1, ev.size)
        assertEquals(10_000L, ev[0].tMs)
        assertEquals(5_000L, ev[0].durationMs)
        assertEquals(Severity.SEVERE, ev[0].severity) // 25/60 < 0.5
    }

    @Test fun energyTrapezoidTimeWeightedAndGaps() {
        val secs = listOf(sec(0, 60.0, 2.0), sec(1, 60.0, 4.0), sec(2, 60.0, 4.0),
            sec(10, 60.0, 4.0), sec(11, 60.0, 6.0), sec(12, 60.0, null, charging = true))
        val e = EnergyAnalyzer.summarize(secs)
        // segments: 0-1 (3 J), 1-2 (4 J), gap 2-10 not bridged, 10-11 (5 J) -> 12 J over 3 s
        assertEquals(12.0 / 3600, e.energyWh!!, 1e-12)
        assertEquals(4.0, e.avgPowerW!!, 1e-9)
        assertEquals(6.0, e.maxPowerW!!, 0.0); assertEquals(2.0, e.minPowerW!!, 0.0)
        assertEquals(8.0, e.gapSeconds, 0.0)
        assertEquals(1.0, e.chargingSeconds, 0.0)
    }

    @Test fun correlationOnlyReportsCoOccurrence() {
        val secs = (0 until 20).map {
            SecondSample(it, 60.0, null, 40.0, null, null, null, if (it == 15) 30.0 else 80.0, null, null, null, null, null, null, null, null, false, null)
        }
        val ev = com.opmonitor.performance.model.StutterEvent(15_200, StutterKind.SPIKE, Severity.MEDIUM, 60.0, 60, "")
        val note = StutterAnalyzer.correlate(ev, secs)
        assertTrue(note, note.contains("GPU giảm"))
        assertTrue(note.contains("chưa đủ căn cứ"))
    }
}
