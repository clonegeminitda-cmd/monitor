package com.opmonitor.performance.adb

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import com.opmonitor.performance.core.DiagLog

/**
 * Grants the app its own "Usage access" and "Display over other apps" through the shell connection,
 * right after a connection comes up (so the first pairing ends with both granted, no extra button).
 * Runs only when one of them is missing, so later connects cost one local check and no shell call.
 */
object SelfGrant {
    const val USAGE_NAME = "Truy cập dữ liệu sử dụng"
    data class State(val usage: Boolean, val overlay: Boolean) {
        val complete get() = usage && overlay
        /** Vietnamese names of what is still missing. */
        val missing get() = listOfNotNull(if (!usage) USAGE_NAME else null, if (!overlay) "Hiển thị trên ứng dụng khác" else null)
    }

    /**
     * "Usage access": the app-op is allowed, or it is at its default mode and the permission itself
     * was granted (`pm grant`, 1.0.18), which is how UsageStatsManager decides too.
     */
    fun usageAllowed(ctx: Context): Boolean = runCatching {
        val mode = ctx.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        usageAllowed(mode, ctx.checkSelfPermission("android.permission.PACKAGE_USAGE_STATS") == PackageManager.PERMISSION_GRANTED)
    }.getOrDefault(false)

    fun usageAllowed(mode: Int, permissionGranted: Boolean) =
        mode == AppOpsManager.MODE_ALLOWED || (mode == AppOpsManager.MODE_DEFAULT && permissionGranted)

    fun check(ctx: Context): State {
        val usage = usageAllowed(ctx)
        val overlay = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)
        return State(usage, overlay)
    }

    sealed class Outcome {
        object AlreadyGranted : Outcome()
        data class Granted(val names: List<String>) : Outcome()
        data class Failed(val missing: List<String>, val reason: String) : Outcome()
    }

    /**
     * [exec] runs a shell command (AdbManager.exec); [check] reads the current state. Blocking.
     * Kept free of AdbManager so the decision logic is unit-tested without a phone.
     */
    fun ensure(exec: (String) -> String, check: () -> State): Outcome {
        val before = check()
        if (before.complete) return Outcome.AlreadyGranted
        val out = runCatching { exec(PrivilegedShell.GRANT_SELF) }
        val after = check()
        val granted = before.missing - after.missing.toSet()
        return when {
            after.complete -> Outcome.Granted(granted)
            else -> Outcome.Failed(after.missing, out.exceptionOrNull()?.message ?: out.getOrNull()?.trim()?.take(200).orEmpty())
        }.also { o ->
            when (o) {
                is Outcome.Granted -> DiagLog.i("grant", "Tự cấp quyền sau khi kết nối: ${o.names.joinToString(", ")}")
                is Outcome.Failed -> DiagLog.i("grant", "Tự cấp quyền chưa đủ, còn thiếu: ${o.missing.joinToString(", ")} · ${o.reason}")
                else -> {}
            }
        }
    }
}
