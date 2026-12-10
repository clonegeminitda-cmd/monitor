package com.opmonitor.performance.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures follow the AOSP output formats (FrameTracker, ThermalManagerService, /proc/stat,
 * kgsl sysfs). They are NOT captured from a OnePlus 13: firmware compatibility is unverified.
 */
class ParsersTest {
    @Test fun procStatUsage() {
        val a = ProcStat.parse("cpu  100 0 100 800 0 0 0 0 0 0\ncpu0 50 0 50 400 0 0 0 0\ncpu6 10 0 10 80 0 0 0 0\nintr 1 2 3\n")!!
        val b = ProcStat.parse("cpu  200 0 200 1000 0 0 0 0 0 0\ncpu0 100 0 100 500 0 0 0 0\n")!!
        assertEquals(50.0, ProcStat.usage(a.total, b.total)!!, 1e-9)       // busy +200 of +400
        assertEquals(50.0, ProcStat.usage(a.cores[0], b.cores[0])!!, 1e-9)
        assertNull(ProcStat.usage(a.cores[6], b.cores[6]))                 // cpu6 went offline
        assertNull(ProcStat.usage(b.total, b.total))                        // no progress -> unknown, not 0
    }

    @Test fun procStatIowaitIsIdle() {
        val a = ProcStat.parse("cpu  0 0 0 0 0 0 0 0")!!
        val b = ProcStat.parse("cpu  10 0 0 80 10 0 0 0")!!
        assertEquals(10.0, ProcStat.usage(a.total, b.total)!!, 1e-9)
    }

    @Test fun topologySnapdragon8EliteShape() {
        // SM8750: cpu0-5 performance cluster, cpu6-7 prime cluster (values per Qualcomm specs).
        val c = CpuTopologyParser.parse("policy0 0 1 2 3 4 5 3532800\npolicy6 6 7 4320000\n")
        assertEquals(2, c.size)
        assertEquals(listOf(6, 7), CpuTopologyParser.primeCluster(c)!!.cpus)
        assertNull(CpuTopologyParser.primeCluster(CpuTopologyParser.parse("policy0 0 1 2 3 1000\npolicy4 4 5 6 7 1000\n")))
    }

    @Test fun sfLatency() {
        val text = buildString {
            append("16666666\n")
            append("0\t0\t0\n0\t0\t0\n")
            append("1000\t2000\t1500\n")
            append("3000\t4000\t3500\n")
            append("5000\t9223372036854775807\t5500\n")
            append("\n")
        }
        val l = SfLatency.parse(text)
        assertEquals(16666666L, l.refreshPeriodNs)
        assertEquals(listOf(2000L, 4000L), l.presentNs.toList())
        assertEquals(1, l.pending)
        assertEquals(5, l.slots)
        assertTrue(SfLatency.parse("16666666\n").layerMissing)
    }

    @Test fun layerResolverPrefersSurfaceView() {
        val list = """
            Display 0 HWC layers:
            com.tencent.ig/com.epicgames.ue4.SplashActivity#1201
            SurfaceView[com.tencent.ig/com.epicgames.ue4.GameActivity]#1309(BLAST Consumer)1309
            Background for SurfaceView[com.tencent.ig/com.epicgames.ue4.GameActivity]#1310
            com.tencent.ig/com.epicgames.ue4.GameActivity#1300
            StatusBar#88
        """.trimIndent()
        val c = LayerResolver.candidates(list, "com.tencent.ig")
        assertEquals("SurfaceView[com.tencent.ig/com.epicgames.ue4.GameActivity]#1309(BLAST Consumer)1309", c.first())
        assertTrue(c.none { it.startsWith("Background for") })
        assertEquals(3, c.size)
    }

    @Test fun shellQuoting() {
        assertEquals("'a b'\\''c'", LayerResolver.quote("a b'c"))
        assertNull(LayerResolver.quote("evil\nreboot"))
    }

    @Test fun thermalService() {
        val text = """
            IsStatusOverride: false
            Thermal Status: 1
            Cached temperatures:
            	Temperature{mValue=20.0, mType=0, mName=old, mStatus=0}
            HAL Ready: true
            Current temperatures from HAL:
            	Temperature{mValue=41.5, mType=0, mName=cpu-1-0-0, mStatus=0}
            	Temperature{mValue=44.25, mType=0, mName=cpu-1-1-0, mStatus=0}
            	Temperature{mValue=39.0, mType=1, mName=gpuss-0, mStatus=0}
            	Temperature{mValue=36.4, mType=2, mName=battery, mStatus=0}
            	Temperature{mValue=35.1, mType=3, mName=skin-therm, mStatus=0}
            Current cooling devices from HAL:
            	CoolingDevice{mValue=0, mType=2, mName=cpu-cluster0}
        """.trimIndent()
        val t = ThermalSnapshot.parse(text)
        assertEquals(1, t.status)
        assertEquals(44.25, t.maxOfType(ThermalSnapshot.TYPE_CPU)!!, 1e-9)
        assertEquals(39.0, t.maxOfType(ThermalSnapshot.TYPE_GPU)!!, 1e-9)
        assertEquals(35.1, t.maxOfType(ThermalSnapshot.TYPE_SKIN)!!, 1e-9)
        assertTrue(t.temps.none { it.name == "old" })
    }

    @Test fun gpuFormats() {
        assertEquals(45.0, GpuParsers.percent("45 %")!!, 0.0)
        assertEquals(7.0, GpuParsers.percent("7\n")!!, 0.0)
        assertNull(GpuParsers.percent("cat: /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage: Permission denied"))
        assertEquals(25.0, GpuParsers.gpubusy("  250000   1000000")!!, 1e-9)
        assertEquals(0.0, GpuParsers.gpubusy("0 0")!!, 0.0)
        assertNull(GpuParsers.gpubusy("garbage"))
        assertEquals(1100.0, GpuParsers.clockMhz("1100000000")!!, 1e-9)
        assertEquals(680.0, GpuParsers.clockMhz("680")!!, 1e-9)
    }

    @Test fun foregroundParse() {
        assertEquals("com.miHoYo.GenshinImpact", ForegroundParser.parse(
            "  topResumedActivity=ActivityRecord{4b1e3a2 u0 com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity t123}"))
        assertEquals("com.android.launcher", ForegroundParser.parse(
            "    mResumedActivity: ActivityRecord{a1 u0 com.android.launcher/.Launcher t1}"))
        assertNull(ForegroundParser.parse("nothing here"))
    }

    @Test fun sectionsAndGetprop() {
        val s = Sections.split("@@A\nx\ny\n@@B\nz\n")
        assertEquals("x\ny\n", s["A"]); assertEquals("z\n", s["B"])
        val p = GetpropParser.parse("[ro.product.model]: [CPH2653]\n[ro.build.version.release]: [16]\n")
        assertEquals("CPH2653", p["ro.product.model"])
    }
}
