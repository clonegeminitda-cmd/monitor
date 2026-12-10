package com.opmonitor.performance.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Decision logic of the automatic grant after connecting (no phone: exec and the permission check are fakes). */
// Robolectric: SelfGrant logs through DiagLog -> android.util.Log, which a plain JVM test cannot load.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE)
class SelfGrantTest {
    @Test fun nothingRunsWhenBothGranted() {
        var calls = 0
        val o = SelfGrant.ensure({ calls++; "done" }, { SelfGrant.State(usage = true, overlay = true) })
        assertEquals(SelfGrant.Outcome.AlreadyGranted, o)
        assertEquals(0, calls)
    }

    @Test fun firstConnectGrantsBoth() {
        var granted = false
        var cmd = ""
        val o = SelfGrant.ensure({ cmd = it; granted = true; "done" }, { SelfGrant.State(granted, granted) })
        assertEquals(PrivilegedShell.GRANT_SELF, cmd)
        assertTrue(cmd.contains("GET_USAGE_STATS allow") && cmd.contains("SYSTEM_ALERT_WINDOW allow"))
        assertEquals(SelfGrant.Outcome.Granted(listOf("Truy cập dữ liệu sử dụng", "Hiển thị trên ứng dụng khác")), o)
    }

    @Test fun onlyMissingOneIsReported() {
        var granted = false
        val o = SelfGrant.ensure({ granted = true; "done" }, { SelfGrant.State(usage = true, overlay = granted) })
        assertEquals(SelfGrant.Outcome.Granted(listOf("Hiển thị trên ứng dụng khác")), o)
    }

    @Test fun shellErrorLeavesMissingList() {
        val o = SelfGrant.ensure({ throw AdbException("Chưa kết nối gỡ lỗi không dây") }, { SelfGrant.State(usage = false, overlay = true) })
        assertEquals(SelfGrant.Outcome.Failed(listOf("Truy cập dữ liệu sử dụng"), "Chưa kết nối gỡ lỗi không dây"), o)
    }

    @Test fun commandRanButAndroidRefused() {
        val o = SelfGrant.ensure({ "Security exception: ...\ndone" }, { SelfGrant.State(usage = false, overlay = false) })
        assertTrue(o is SelfGrant.Outcome.Failed && o.missing.size == 2)
    }

    @Test fun pmGrantCountsAsUsageAccess() {
        // 1.0.18: OxygenOS 16 refuses `appops set` from the shell, so `pm grant` goes first...
        val cmd = PrivilegedShell.GRANT_SELF
        assertTrue(cmd.indexOf("pm grant com.opmonitor.performance android.permission.PACKAGE_USAGE_STATS") in 0 until cmd.indexOf("appops set"))
        assertTrue(cmd.contains("pm grant com.opmonitor.performance android.permission.SYSTEM_ALERT_WINDOW"))
        // ...and a granted permission with the app-op at its default mode is usage access
        assertTrue(SelfGrant.usageAllowed(android.app.AppOpsManager.MODE_ALLOWED, false))
        assertTrue(SelfGrant.usageAllowed(android.app.AppOpsManager.MODE_DEFAULT, true))
        assertTrue(!SelfGrant.usageAllowed(android.app.AppOpsManager.MODE_DEFAULT, false))
        assertTrue(!SelfGrant.usageAllowed(android.app.AppOpsManager.MODE_IGNORED, true)) // the user switched it off
    }
}
