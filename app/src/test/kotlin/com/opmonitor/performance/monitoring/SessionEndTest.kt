package com.opmonitor.performance.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ending a run by tap (flush) or by leaving the game (paused tail) must not invent seconds. */
class SessionEndTest {
    private val S = 1_000_000_000L

    @Test fun flushWritesOnlySecondsThatEnded() {
        val rec = SessionRecorder("g", "G", 0, 0)
        rec.finalizeSeconds(5 * S + S / 2, flush = true)
        assertEquals(5, rec.seconds.size) // 5.5 s: five full seconds, the half second is dropped
        assertTrue(rec.seconds.all { it.fps == null }) // no frame data: missing, never 0
    }

    @Test fun pausedTailIsTrimmed() {
        val rec = SessionRecorder("g", "G", 0, 0)
        rec.finalizeSeconds(10 * S, flush = true)
        rec.pausedSinceNs = 10 * S + S / 3       // left the game at 10.33 s
        rec.finalizeSeconds(41 * S, flush = true) // ended 30 s later
        assertEquals(41, rec.seconds.size)
        rec.trimPausedTail()
        assertEquals(11, rec.seconds.size)        // 0..10 kept (second 10 started before leaving)
    }

    @Test fun lastSecondsAreCutWithTheirFrames() {
        val rec = SessionRecorder("g", "G", 0, 0)
        val frames = (1..1200).map { it * 8_333_333L } // 120 fps for 10 s
        var t = S / 2
        while (t <= 10 * S) {
            val rows = frames.filter { it <= t }.takeLast(127)
            rec.frames.ingest(SfLatency.parse("8333333\n" + "0\t0\t0\n".repeat(127 - rows.size) + rows.joinToString("") { "${it - 1000}\t$it\t${it - 500}\n" }), t, false)
            t += S / 2
        }
        rec.finalizeSeconds(10 * S, flush = true)
        assertEquals(10, rec.seconds.size)
        rec.trimTail(5)
        assertEquals(5, rec.seconds.size)
        val f = rec.frameSeries()
        assertTrue(f.endMs.all { it < 5000 })
        // ~120 intervals per kept second that has frame data (second 0 is before the first poll's history)
        val withData = rec.seconds.count { it.fps != null }
        assertTrue("${f.size} for $withData s", f.size in withData * 120 - 10..withData * 120 + 1)
        rec.trimTail(99)
        assertEquals(0, rec.seconds.size)
        assertEquals(0, rec.frameSeries().size)
    }

    /** User report: AVG read higher than the FPS of the seconds. A freeze must count in AVG. */
    @Test fun aFreezeCountsInTheAverage() {
        val rec = SessionRecorder("g", "G", 0, 0)
        // 60 fps for 12 s, but nothing presented from 4.0 s to 6.5 s (the game froze)
        val frames = (1..720).map { it * 16_666_667L }.filter { it < 4 * S || it > 6 * S + S / 2 }
        var t = S / 2
        while (t <= 12 * S) {
            val rows = frames.filter { it <= t }.takeLast(127)
            rec.frames.ingest(SfLatency.parse("8333333\n" + "0\t0\t0\n".repeat(127 - rows.size) + rows.joinToString("") { "${it - 1000}\t$it\t${it - 500}\n" }), t, false)
            t += S / 2
        }
        rec.finalizeSeconds(12 * S, flush = true)
        assertEquals(0.0, rec.seconds[4].fps!!, 0.0)       // a frozen second is 0 FPS, not missing
        val perSecond = rec.seconds.mapNotNull { it.fps }.average()
        val s = com.opmonitor.performance.analysis.FpsStatistics.summarize(rec.frameSeries(), rec.seconds, 60)
        assertEquals(perSecond, s.avgFps!!, 1.0)          // was ~60 when the 2.5 s interval was dropped
        assertTrue(s.avgFps!! < 56)
        assertTrue(s.low1!! <= s.avgFps!!)
        assertTrue(rec.frameSeries().frameTimeMs.any { it > 2000 }) // the freeze is one long frame
        // time with no frame data (screen off) is still left out
        val off = SessionRecorder("g", "G", 0, 0)
        t = S / 2
        while (t <= 12 * S) {
            if (t in 4 * S..7 * S) off.markScreenOff(t)
            val rows = frames.filter { it <= t }.takeLast(127)
            off.frames.ingest(SfLatency.parse("8333333\n" + "0\t0\t0\n".repeat(127 - rows.size) + rows.joinToString("") { "${it - 1000}\t$it\t${it - 500}\n" }), t, false)
            t += S / 2
        }
        off.finalizeSeconds(12 * S, flush = true)
        assertTrue(off.frameSeries().frameTimeMs.none { it > 100 })
    }

    @Test fun firstSecondsAreCutWithTheirFrames() {
        val rec = SessionRecorder("g", "G", 0, 1_000_000)
        val frames = (1..1200).map { it * 8_333_333L }
        var t = S / 2
        while (t <= 10 * S) {
            val rows = frames.filter { it <= t }.takeLast(127)
            rec.frames.ingest(SfLatency.parse("8333333\n" + "0\t0\t0\n".repeat(127 - rows.size) + rows.joinToString("") { "${it - 1000}\t$it\t${it - 500}\n" }), t, false)
            t += S / 2
        }
        rec.finalizeSeconds(10 * S, flush = true)
        val fps3 = rec.seconds[3].fps
        rec.trimTail(2)
        rec.trimHead(3)
        assertEquals(5, rec.seconds.size)                 // seconds 3..7 kept
        assertEquals((0 until 5).toList(), rec.seconds.map { it.t })
        assertEquals(fps3, rec.seconds[0].fps)
        assertEquals(1_003_000L, rec.savedStartWallMs)    // the session starts 3 s later
        val f = rec.frameSeries()
        assertTrue(f.endMs.all { it in 0 until 5000 })    // re-timed from the kept start
        assertTrue(f.size in 590..600)
        rec.trimHead(0)
        assertEquals(5, rec.seconds.size)
        rec.trimHead(99)
        assertEquals(0, rec.frameSeries().size)
    }
}
