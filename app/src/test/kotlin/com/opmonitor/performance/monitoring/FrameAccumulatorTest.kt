package com.opmonitor.performance.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameAccumulatorTest {
    private val S = 1_000_000_000L
    private fun dump(times: List<Long>): SfLatency {
        val rows = times.takeLast(127)
        val text = "16666666\n" + List(127 - rows.size) { "0\t0\t0\n" }.joinToString("") +
            rows.joinToString("") { "${it - 1000}\t$it\t${it - 500}\n" }
        return SfLatency.parse(text)
    }

    @Test fun contiguousPollsCountEveryFrameOnce() {
        val start = 10 * S
        val frames = (1..240).map { start + it * 16_666_667L } // 60 fps for 4 s
        val acc = FrameAccumulator(start)
        var t = start
        while (t <= start + 4 * S + S / 2) {
            acc.ingest(dump(frames.filter { it <= t }), t, false)
            t += S / 2
        }
        assertEquals(240, acc.count)
        assertTrue(acc.isCovered(start, start + 4 * S))
        assertEquals(60, acc.framesIn(start + S, start + 2 * S))
        assertEquals(16.667, acc.avgFrameTimeIn(start + S, start + 2 * S)!!, 1e-2)
    }

    @Test fun bufferOverflowBreaksChainAndCoverage() {
        val start = 0L
        val frames = (1..1200).map { it * 8_333_333L } // 120 fps for 10 s
        val acc = FrameAccumulator(start)
        acc.ingest(dump(frames.filter { it <= 1 * S }), 1 * S, false)
        // next poll only 5 s later: 600 frames happened, buffer holds 127 -> gap
        acc.ingest(dump(frames.filter { it <= 6 * S }), 6 * S, false)
        assertEquals(1, acc.overflowCount)
        assertFalse(acc.isCovered(2 * S, 3 * S))   // lost frames -> those seconds are missing
        assertTrue(acc.isCovered(6 * S - 900_000_000L, 6 * S - 100_000_000L)) // complete again from the oldest buffered frame
        val fs = acc.toFrameSeries()
        assertTrue(fs.frameTimeMs.all { it < 9f }) // no fabricated 5 s interval
    }

    @Test fun staticScreenIsZeroFpsNotMissing() {
        val acc = FrameAccumulator(0)
        val frames = (1..60).map { it * 16_666_667L }
        acc.ingest(dump(frames), S, false)
        acc.ingest(dump(frames), 2 * S, false)
        acc.ingest(dump(frames), 3 * S, false)
        assertTrue(acc.isCovered(S, 2 * S))
        assertEquals(0, acc.framesIn(S + 100, 2 * S))
        assertEquals(0.0, acc.currentFps()!!, 0.0)
    }

    @Test fun missingLayerStopsCoverage() {
        val acc = FrameAccumulator(0)
        acc.ingest(dump((1..60).map { it * 16_666_667L }), S, false)
        acc.ingest(SfLatency.parse("16666666\n"), 2 * S, false)
        acc.ingest(SfLatency.parse("16666666\n"), 3 * S, false)
        assertFalse(acc.isCovered(S + 1, 2 * S))
        assertNull(acc.currentFps())
    }
}
