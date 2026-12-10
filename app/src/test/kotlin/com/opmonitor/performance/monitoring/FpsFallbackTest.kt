package com.opmonitor.performance.monitoring

import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.model.SecondSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FpsFallbackTest {
    private val S = 1_000_000_000L

    /** Android 15/16 `--list` wraps names; `--latency` needs the bare name. */
    @Test fun layerNamesFromNewFrontEndList() {
        val list = """
            RequestedLayerState{com.vng.pubgmobile/com.epicgames.ue4.GameActivity#3040 parentId=3020}
            RequestedLayerState{SurfaceView[com.vng.pubgmobile/com.epicgames.ue4.GameActivity]#3045 parentId=3040 z=-2}
            RequestedLayerState{SurfaceView[com.vng.pubgmobile/com.epicgames.ue4.GameActivity](BLAST)#3048 parentId=3045}
            RequestedLayerState{Background for SurfaceView[com.vng.pubgmobile/com.epicgames.ue4.GameActivity]#3046 parentId=3045 z=-2147483648}
            RequestedLayerState{StatusBar#88 parentId=12 layerStack=0}
            RequestedLayerState{Display Root#0}
        """.trimIndent()
        val c = LayerResolver.candidates(list, "com.vng.pubgmobile")
        assertEquals("SurfaceView[com.vng.pubgmobile/com.epicgames.ue4.GameActivity](BLAST)#3048", c.first())
        assertTrue(c.none { it.startsWith("RequestedLayerState") || it.contains("parentId") || it.startsWith("Background") })
        assertEquals("Display Root#0", LayerResolver.nameOf("RequestedLayerState{Display Root#0}"))
        assertEquals("a b(BLAST)#1", LayerResolver.nameOf("  a b(BLAST)#1  "))
    }

    @Test fun flipParserFormats() {
        assertEquals(0x1e240L, FlipParser.parse("Result: Parcel(0001e240   '@...')"))
        assertEquals(0x1e240L, FlipParser.parse("Result: Parcel(00000000 0001e240   '....@...')"))
        assertNull(FlipParser.parse("Result: Parcel(Error: 0xffffffb6 (Not a data message))"))
        assertNull(FlipParser.parse("service: not found"))
    }

    @Test fun flipCounterRatesWrapAndGaps() {
        val f = FlipCounter()
        var t = 10 * S; var v = 0xFFFFFF00L
        repeat(9) { f.add(t, v and 0xffffffffL); t += S / 2; v += 30 } // 60 fps across a 32-bit wrap
        assertEquals(60.0, f.framesIn(10 * S, 11 * S)!!, 1e-9)
        assertEquals(60.0, f.framesIn(13 * S, 14 * S)!!, 1e-9)
        assertEquals(60.0, f.currentFps()!!, 1e-9)
        assertNull(f.framesIn(13 * S, 16 * S)) // after the last sample
        val g = FlipCounter()
        g.add(0, 100); g.add(S / 2, 130); g.add(4 * S, 200) // 3.5 s without a sample
        assertNull(g.framesIn(S, 2 * S))
        val r = FlipCounter()
        r.add(0, 5000); r.add(S / 2, 5030); r.add(S, 10); r.add(3 * S / 2, 40) // counter reset
        assertNull(r.framesIn(0, S + S / 4))
        assertEquals(30.0, r.framesIn(S, 3 * S / 2)!!, 1e-9)
    }

    @Test fun recorderUsesFlipsWhenNoLayerAndMarksEstimated() {
        val start = 100 * S
        val rec = SessionRecorder("g", "G", start, 0)
        var t = start; var v = 1000L
        while (t <= start + 6 * S) { rec.flips.add(t, v); t += S / 2; v += 45 } // 90 fps, no per-frame data
        rec.finalizeSeconds(start + 9 * S)
        val withFps = rec.seconds.filter { it.fps != null }
        assertTrue(withFps.size >= 5)
        withFps.forEach {
            assertEquals(90.0, it.fps!!, 0.05)
            assertEquals(1000.0 / 90, it.frameTimeAvgMs!!, 1e-6)
            assertTrue(it.flags and SecondSample.FLAG_FPS_ESTIMATED != 0)
        }
        val sum = FpsStatistics.summarize(rec.frames.toFrameSeries(), rec.seconds, 60)
        assertEquals(90.0, sum.avgFps!!, 0.05)
        assertNull(sum.low1Frame) // no per-frame data, so no frame-time percentiles
        assertEquals(100.0, sum.secondsAtOrAboveTargetPct!!, 1e-9)
    }
}
