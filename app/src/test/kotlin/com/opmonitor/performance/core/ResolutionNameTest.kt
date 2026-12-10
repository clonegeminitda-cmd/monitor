package com.opmonitor.performance.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResolutionNameTest {
    @Test fun onePlus13Modes() {
        assertEquals("2K (QHD+)", ResolutionName.name(3168, 1440))   // màn 2K mặc định
        assertEquals("FHD+", ResolutionName.name(2376, 1080))        // chế độ FHD+ trong Cài đặt
        assertEquals("FHD+", ResolutionName.name(1080, 2376))        // dọc hay ngang như nhau
    }
    @Test fun classic16by9() {
        assertEquals("FHD", ResolutionName.name(1920, 1080))
        assertEquals("HD", ResolutionName.name(1280, 720))
        assertEquals("4K", ResolutionName.name(3840, 2160))
        assertEquals("2K (QHD)", ResolutionName.name(2560, 1440))
        assertEquals("HD+", ResolutionName.name(1600, 720))
    }
    @Test fun gameRenderScales() {
        assertEquals("960p · giữa HD và FHD", ResolutionName.name(2112, 960))   // 2/3 của 3168×1440
        assertEquals("1260p · giữa FHD và 2K", ResolutionName.name(2772, 1260))
        assertEquals("1782×810 · 810p · giữa HD và FHD", ResolutionName.label("1782×810"))
        assertEquals("360p · dưới SD", ResolutionName.name(792, 360))
    }
    @Test fun labelFormats() {
        assertEquals("2376x1080 · FHD+", ResolutionName.label("2376x1080"))
        assertEquals("màn 3168x1440 · 2K (QHD+)", ResolutionName.label("màn 3168x1440"))
        assertEquals("?", ResolutionName.label("?"))
    }
    @Test fun overlayTag() {
        assertEquals("FHD+", ResolutionName.short(2376, 1080))
        assertEquals("2K+", ResolutionName.short(3168, 1440))
        assertNull(ResolutionName.short(2112, 960))
    }
}
