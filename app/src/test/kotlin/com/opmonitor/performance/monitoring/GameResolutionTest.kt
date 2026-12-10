package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The game's render size from SurfaceFlinger's HWC layer table, never the display size. */
class GameResolutionTest {
    private val layer = "70b6630 SurfaceView[com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity](BLAST)#1311"

    @Test fun sourceCropIsTheRenderSize() {
        val out = """
 SurfaceView[com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity](BLAST)#1311
  rel      0 |            0 |     DEVICE |          0 |    0    0 3168 1440 |    0.0    0.0 2112.0  960.0 |              [*]
--
 Background for SurfaceView[com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity]#1312
  rel     -1 |            0 |     DEVICE |          0 |    0    0 3168 1440 |    0.0    0.0   16.0   16.0 |              [ ]
"""
        val r = GameResolution.parse(out, layer)!!
        assertEquals("2112×960", r.text)            // the game renders at 2/3 of the 3168×1440 screen
        assertEquals(3168, r.shownW); assertEquals(1440, r.shownH)
        assertEquals(66.7, r.scalePct!!, 0.1)
    }

    @Test fun portraitBufferIsWrittenLandscapeFirst() {
        val out = " SurfaceView[com.x.y/com.x.y.Main]#5\n  rel 0 | 0 | DEVICE | 4 | 0 0 3168 1440 | 0.0 0.0 1080.0 2376.0 | [*]\n"
        assertEquals("2376×1080", GameResolution.parse(out, "SurfaceView[com.x.y/com.x.y.Main]#9")!!.text)
    }

    @Test fun nothingUsableMeansUnknown() {
        assertNull(GameResolution.parse("", layer))
        assertNull(GameResolution.parse("Unknown option --hwclayers\n", layer))
        assertNull(GameResolution.parse(" SurfaceView[com.other/A]#1\n  rel 0 | 0 | DEVICE | 0 | 0 0 3168 1440 | 0.0 0.0 1280.0 720.0 | [ ]\n", layer))
        assertNull(GameResolution.parse(" SurfaceView[com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity]#1\n  rel 0 | 0 | DEVICE | 0 | 0 0 0 0 | 0.0 0.0 0.0 0.0 | [ ]\n", layer))
    }

    @Test fun commandOnlyTakesAPackageName() {
        assertEquals("dumpsys SurfaceFlinger --hwclayers 2>/dev/null | grep -F -A2 'SurfaceView[com.miHoYo.GenshinImpact/' | head -40",
            PrivilegedShell.hwcLayers("com.miHoYo.GenshinImpact", false))
        assertTrue(PrivilegedShell.hwcLayers("com.a.b", true)!!.startsWith("dumpsys SurfaceFlinger 2>/dev/null |"))
        for (bad in listOf("com.x';id;'", "com x.y", "\$(id)", "com")) assertNull(PrivilegedShell.hwcLayers(bad, false))
    }
}
