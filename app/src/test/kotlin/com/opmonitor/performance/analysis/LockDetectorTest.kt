package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.SecondSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Game-capped stretches (map at 30 FPS, victory screen at 60) versus genuine slowdowns. */
class LockDetectorTest {
    /** Frame times of one second (they sum to 1000 ms). */
    private fun even(fps: Int) = List(fps) { 1000f / fps }
    /** 30 FPS on average but alternating 25 / 41.7 ms: a struggling GPU, not a cap. */
    private val uneven30 = List(30) { if (it % 2 == 0) 25f else 1000f / 24 }
    /** Ramp second: half at 120, half at 30. */
    private val ramp = List(60) { 1000f / 120 } + List(15) { 1000f / 30 }

    private class Session(val frames: FrameSeries, val seconds: List<SecondSample>)

    private fun session(plan: List<List<Float>>): Session {
        val ft = ArrayList<Float>(); val end = ArrayList<Int>()
        var t = 0.0
        for (sec in plan) for (x in sec) { t += x; ft += x; end += kotlin.math.floor(t - 0.001).toInt() }
        val frames = FrameSeries(ft.toFloatArray(), end.toIntArray())
        val counts = IntArray(plan.size)
        for (e in frames.endMs) if (e / 1000 in counts.indices) counts[e / 1000]++
        val secs = plan.indices.map { SecondSample(it, counts[it].toDouble(), null, null, null, null, null, null, null, null, null, null, null, null, null, null, false, null) }
        return Session(frames, secs)
    }

    private fun repeat(n: Int, sec: List<Float>) = List(n) { sec }

    @Test fun mapAt30InsideA120Session() {
        val s = session(repeat(19, even(120)) + listOf(ramp) + repeat(10, even(30)) + repeat(20, even(120)))
        val locks = LockDetector.detect(s.frames, s.seconds)
        assertEquals(listOf(LockSegment(19, 30, 30)), locks) // the ramp second goes with the stretch
        val scope = FpsScope.of(s.frames, s.seconds, locks)
        assertEquals(11, scope.excludedSeconds)
        assertEquals(39, scope.seconds.size)
        assertEquals(s.seconds.size, scope.timeline.size)
        assertTrue(scope.timeline.subList(19, 30).all { it.fps == null })
        val kept = FpsStatistics.summarize(scope.frames, scope.seconds, 120)
        val whole = FpsStatistics.summarize(s.frames, s.seconds, 120)
        assertEquals(120.0, kept.minFps!!, 1.0)
        assertEquals(120.0, kept.avgFps!!, 1.0)
        assertTrue(whole.avgFps!! < 110)
        // the drop into the cap is not a stutter once the stretch is out
        assertTrue(StutterAnalyzer.analyze(scope.frames, scope.timeline).isEmpty())
    }

    @Test fun victoryScreenAt60() {
        val s = session(repeat(30, even(120)) + repeat(6, even(60)))
        assertEquals(listOf(LockSegment(30, 36, 60)), LockDetector.detect(s.frames, s.seconds))
    }

    @Test fun genuineSlowdownsAreKept() {
        // uneven 30 FPS for 8 s: same average as a cap, but the frames are not paced
        val a = session(repeat(20, even(120)) + repeat(8, uneven30) + repeat(20, even(120)))
        assertTrue(LockDetector.detect(a.frames, a.seconds).isEmpty())
        // FPS wandering between 40 and 70 never holds one cap
        val b = session(repeat(20, even(120)) + listOf(40, 55, 70, 48, 62, 44, 66, 52).map { even(it) } + repeat(20, even(120)))
        assertTrue(LockDetector.detect(b.frames, b.seconds).isEmpty())
        // two seconds at a cap are too short to call
        val c = session(repeat(20, even(120)) + repeat(2, even(30)) + repeat(20, even(120)))
        assertTrue(LockDetector.detect(c.frames, c.seconds).isEmpty())
    }

    @Test fun capAtTheMainLevelIsTheGameSetting() {
        // a game set to 60 FPS runs at 60 all along: nothing to exclude
        val s = session(repeat(40, even(60)))
        assertTrue(LockDetector.detect(s.frames, s.seconds).isEmpty())
        // 60 main level with a 30 FPS map
        val m = session(repeat(20, even(60)) + repeat(5, even(30)) + repeat(20, even(60)))
        assertEquals(listOf(LockSegment(20, 25, 30)), LockDetector.detect(m.frames, m.seconds))
    }

    @Test fun estimatedSecondsAreNeverFlagged() {
        val s = session(repeat(20, even(120)) + repeat(8, even(30)) + repeat(20, even(120)))
        val est = s.seconds.map { if (it.t in 20..27) it.copy(flags = SecondSample.FLAG_FPS_ESTIMATED) else it }
        val noFrames = FrameSeries(FloatArray(0), IntArray(0))
        assertTrue(LockDetector.detect(noFrames, est).isEmpty())
    }

    // --- 1.0.30: the phone's heat cap versus the game's own cap ---
    private fun heated(s: Session, temp: (Int) -> Double?, status: (Int) -> Int? = { null }, cap: (Int) -> Double? = { null }) =
        s.seconds.map { it.copy(tempBattery = temp(it.t), thermalStatus = status(it.t), capPrimeMhz = cap(it.t)) }

    @Test fun veryHotBatteryMeansTheCapIsThePhones() {
        val s = session(repeat(60, even(120)) + repeat(40, even(60)))
        val secs = heated(s, { if (it >= 55) 46.5 else 41.0 })
        val g = LockDetector.detect(s.frames, secs).single()
        assertEquals(LockKind.THERMAL, g.kind); assertEquals(46.5, g.tempC!!, 1e-9)
    }

    @Test fun thermalStatusMeansTheCapIsThePhones() {
        val s = session(repeat(60, even(120)) + repeat(40, even(60)))
        assertEquals(LockKind.THERMAL, LockDetector.detect(s.frames, heated(s, { 39.0 }, { if (it >= 60) 2 else 0 })).single().kind)
    }

    @Test fun warmWithoutLoweredCeilingStaysTheGames() {
        val s = session(repeat(60, even(120)) + repeat(10, even(30)) + repeat(30, even(120)))
        val warm = heated(s, { 44.0 }, cap = { 3800.0 })
        assertEquals(LockKind.GAME, LockDetector.detect(s.frames, warm).single().kind)
        val throttled = heated(s, { 44.0 }, cap = { if (it in 58..70) 3000.0 else 3800.0 })
        assertEquals(LockKind.THERMAL, LockDetector.detect(s.frames, throttled).single().kind)
    }

    @Test fun heatCapsCountUnlessFlipped() {
        val game = LockSegment(10, 20, 30); val heat = LockSegment(40, 90, 60, LockKind.THERMAL)
        assertEquals(listOf(game), FpsScope.excludedOf(listOf(game, heat), emptySet()))
        assertEquals(listOf(heat), FpsScope.excludedOf(listOf(game, heat), setOf(10, 40)))
    }
}
