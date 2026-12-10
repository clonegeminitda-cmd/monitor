package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sources confirmed on OnePlus 13 / OxygenOS 16 (CPH2653_16.0.10.501): kgsl denied, gpuwork, FrameTimeline. */
class Android16SourcesTest {
    private val S = 1_000_000_000L

    private fun work(vararg rows: String) = GpuWorkDump.parse(
        "GPU work information.\ngpu_id uid total_active_duration_ns total_inactive_duration_ns\n" + rows.joinToString("\n") + "\n")

    @Test fun gpuWorkDumpFormats() {
        val d = work("0 1000 5000 100", "[errors:3]0 10234 7000000 12", "0 1003 0 0")
        assertNull(d.unavailable)
        assertEquals(3, d.activeNs.size)
        assertEquals(7_000_000L, d.activeNs[GpuWorkDump.key(0, 10234)])
        assertEquals("GPU work information is not available.", GpuWorkDump.parse("GPU work information is not available.\n").unavailable)
        assertNotNull(GpuWorkDump.parse("Permission Denial: can't dump gpu from pid=1, uid=10200\n").unavailable)
        assertNotNull(GpuWorkDump.parse("").unavailable)
        assertTrue(work().activeNs.isEmpty()) // header only: available, nothing recorded yet
    }

    @Test fun gpuWorkPercentFromActiveTime() {
        val tr = GpuWorkTracker()
        var game = 0L; var sys = 0L
        assertNull(tr.update(work("0 10234 $game 0", "0 1000 $sys 0"), 10 * S)) // baseline only
        for (i in 1..4) {
            game += 450_000_000L; sys += 50_000_000L                      // 45 % + 5 % per second
            val v = tr.update(work("0 10234 $game 0", "0 1000 $sys 0"), (10 + i) * S)
            assertEquals(50.0, v!!, 1e-9)
        }
        // a UID that starts using the GPU between two dumps counts from zero
        game += 300_000_000L
        assertEquals(50.0, tr.update(work("0 10234 $game 0", "0 1000 $sys 0", "0 10500 200000000 0"), 15 * S)!!, 1e-6)
    }

    @Test fun gpuWorkSmoothsLateReportsCapsAndResets() {
        val tr = GpuWorkTracker()
        tr.update(work("0 10234 0 0"), 0)
        // the driver delivers two 1 s periods at once, then nothing: the 3 s window averages it
        assertEquals(0.0, tr.update(work("0 10234 0 0"), S)!!, 1e-9)
        assertEquals(60.0, tr.update(work("0 10234 1200000000 0"), 2 * S)!!, 1e-9)
        assertEquals(40.0, tr.update(work("0 10234 1200000000 0"), 3 * S)!!, 1e-9)
        // overlapping work of different UIDs never shows more than 100 %
        val cap = GpuWorkTracker()
        cap.update(work("0 1 0 0", "0 2 0 0"), 0)
        assertEquals(100.0, cap.update(work("0 1 900000000 0", "0 2 800000000 0"), S)!!, 1e-9)
        // statsd cleared the map: no value, baseline restarts, values resume
        val r = GpuWorkTracker()
        r.update(work("0 10234 5000000000 0"), 0)
        r.update(work("0 10234 5500000000 0"), S)
        assertNull(r.update(work("0 10234 100000000 0"), 2 * S))
        assertEquals(1, r.resets)
        assertEquals(30.0, r.update(work("0 10234 400000000 0"), 3 * S)!!, 1e-9)
        // long gap (screen off, ADB lost): no average across it
        assertNull(r.update(work("0 10234 900000000 0"), 20 * S))
        assertNull(r.update(GpuWorkDump.parse("GPU work map is not available.\n"), 21 * S))
    }

    @Test fun shellTickAddsGpuWorkOnlyWhenAsked() {
        val with = PrivilegedShell.tick(null, true, null, null, false, gpuWork = true)
        assertTrue(with.contains("echo @@GPUWORK; dumpsys gpu --gpuwork"))
        assertFalse(PrivilegedShell.tick(null, true, null, null, false).contains("gpuwork"))
        val sec = Sections.split("@@STAT\ncpu 1 2 3\n@@GPUWORK\nGPU work information.\ngpu_id uid total_active_duration_ns total_inactive_duration_ns\n0 1000 5 6\n")
        assertEquals(1, GpuWorkDump.parse(sec["GPUWORK"]!!).activeNs.size)
    }

    /** Names exactly as printed by `--list` on the user's phone (hash prefix before SurfaceView). */
    @Test fun layerWithHashPrefixPicksBlastSurface() {
        val list = """
            RequestedLayerState{ActivityRecord{257980843 u0 com.garena.game.df/com.epicgames.ue4.GameActivity t6074}#236993 parentId=236984}
            RequestedLayerState{3c1d2a0 com.garena.game.df/com.epicgames.ue4.GameActivity#236995 parentId=236993}
            RequestedLayerState{Background for 70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity]#255105 parentId=255103 relativeParentId=255099 z=-2147483648}
            RequestedLayerState{70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity](BLAST)#255104 parentId=255103}
            RequestedLayerState{70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity]#255103 parentId=255102 relativeParentId=255099 z=-2}
        """.trimIndent()
        val c = LayerResolver.candidates(list, "com.garena.game.df")
        assertEquals("70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity](BLAST)#255104", c[0])
        assertEquals("70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity]#255103", c[1])
        assertEquals("3c1d2a0 com.garena.game.df/com.epicgames.ue4.GameActivity#236995", c[2])
        assertTrue(c.none { it.contains("Background") || it.contains("ActivityRecord") })
        assertEquals("dumpsys SurfaceFlinger --latency '70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity](BLAST)#255104'",
            PrivilegedShell.sfLatency(c[0]))
    }

    private fun timelineDump(frames: List<Long>, pollNs: Long, displayHz: Int = 120): SfLatency {
        // FrameTimeline: this layer's frames among the last 64 display frames, no zero padding
        val windowStart = pollNs - 64L * S / displayHz
        val rows = frames.filter { it in (windowStart + 1)..pollNs }
        return SfLatency.parse("8333333\n" + rows.joinToString("") { "${it - 2000000}\t$it\t${it - 1000000}\n" } + "\n")
    }

    @Test fun frameTimelineFormatIsRecognised() {
        val frames = (1..30).map { it * 8_333_333L }
        val t = timelineDump(frames, frames.last())
        assertTrue(t.shortWindow)
        assertEquals(30, t.rows)
        assertEquals(30, t.presentNs.size)
        val legacy = SfLatency.parse("16666666\n" + "0\t0\t0\n".repeat(97) + frames.joinToString("") { "${it - 1}\t$it\t${it - 2}\n" })
        assertFalse(legacy.shortWindow)
        // FrameTimeline row without an actual present time is not a shown frame
        val noActual = SfLatency.parse("8333333\n100\t200\t150\n300\t0\t250\n")
        assertEquals(1, noActual.presentNs.size)
        assertFalse(SfLatency.parse("8333333\n").shortWindow)
    }

    @Test fun frameTimelinePolledFastKeepsEveryFrame() {
        val start = 5 * S
        val frames = (1..600).map { start + it * 8_333_333L } // 120 fps for 5 s
        val acc = FrameAccumulator(start)
        var t = start + S / 4
        while (t <= start + 5 * S) { acc.ingest(timelineDump(frames, t), t, false); t += S / 4 }
        assertEquals(0, acc.overflowCount)
        assertTrue(acc.isCovered(start + S, start + 4 * S))
        assertEquals(120, acc.framesIn(start + S, start + 2 * S))
        assertEquals(8.333, acc.avgFrameTimeIn(start + 2 * S, start + 3 * S)!!, 1e-2)
    }

    @Test fun frameTimelinePolledSlowlyIsMissingNotUndercounted() {
        val start = 0L
        val frames = (1..1200).map { it * 8_333_333L } // 120 fps for 10 s
        val acc = FrameAccumulator(start)
        var t = S
        while (t <= 6 * S) { acc.ingest(timelineDump(frames, t), t, false); t += S } // each dump spans only ~0.53 s
        assertTrue(acc.overflowCount >= 4)
        assertFalse(acc.isCovered(2 * S, 3 * S))
        // the covered part right before each poll is still exact
        assertTrue(acc.isCovered(5 * S - 450_000_000L, 5 * S - 60_000_000L))
        assertEquals(46, acc.framesIn(5 * S - 450_000_000L, 5 * S - 60_000_000L))
    }
}
